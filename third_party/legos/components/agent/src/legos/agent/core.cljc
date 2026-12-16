(ns legos.agent.core
  "Materializacion de un agente como composicion declarada.

   Antes: el `AgentDoc` y los RelationDoc `uses` de SLDB decidian el wiring.
   Ahora: las proposiciones Kimun (`legos.onto/uses agent piece`) hacen lo
   mismo. Cada pieza conectada se asigna a un rol por la capability que
   promete (D5): exactamente una `decide`, una `knowledge.read` y una
   `goal.verify`; como maximo una `knowledge.write` entre las restantes; el
   resto queda como callable para la accion `act`. Las conexiones entre
   piezas se derivan del protocolo fijo del loop mas todo par de puertos
   tipo-compatibles entre callables .")

(def role-capabilities
  "Capabilities that must bind exactly one composed piece each."
  ["decide" "knowledge.read" "goal.verify"])

(def writer-capability
  "Capability bound by at most one of the remaining pieces, as `knowledge.write`."
  "knowledge.write")

(defn- fail!
  "Raises `ex-info` with `:type` and `data`."
  [type msg data]
  (throw (ex-info msg (assoc data :type type))))

(declare derived-connections)

(defn- term-name
  "The term name of a tagged node `{:term s}`, or nil for non-term nodes."
  [node]
  (when (map? node) (:term node)))

(defn uses-of
  "The piece ids (terms) that `agent-id` declares via `legos.onto/uses` in `db`."
  [db agent-id]
  (->> (:propositions db)
       (filter #(and (clojure.string/ends-with? (str (:r %)) "/uses")
                     (= agent-id (term-name (:a %)))))
       (keep #(term-name (:b %)))
       vec))

(defn declared-scopes
  "The agent's declared knowledge scopes from the graph: literal objects of
   `legos.onto/can-read` / `can-write` propositions whose subject is the
   agent. Returns `{:read [...] :write [...]}` in declaration order —the
   runtime grants baseline, replacing the AgentDoc `read`/`write` lists."
  [db agent-id]
  (let [lits (fn [rel-suffix]
               (->> (:propositions db)
                    (filter #(and (clojure.string/ends-with? (str (:r %)) rel-suffix)
                                  (= agent-id (term-name (:a %)))
                                  (string? (:b %))))
                    (mapv :b)))]
    {:read (lits "/can-read") :write (lits "/can-write")}))

(defn forks-of
  "Compressed fork summaries delegated by `parent-agent-id`, read back
   from graph propositions (`legos.onto/fork-of` + goal/result/status/
   trace literals): `[{:fork-id :goal :result :status :trace}]`."
  [db parent-agent-id]
  (let [props (filter #(= parent-agent-id (get-in % [:b :term]))
                      (filter #(clojure.string/ends-with? (str (:r %)) "/fork-of") (:propositions db)))
        by-fork (group-by #(get-in % [:a :term]) (:propositions db))
        val-of (fn [fork-id suffix]
                 (some #(when (clojure.string/ends-with? (str (:r %)) suffix) (:b %))
                       (get by-fork fork-id)))]
    (vec (for [{:keys [a]} props
               :let [fork-id (get-in a [:term])]]
           {:fork-id fork-id
            :goal (val-of fork-id "/fork-goal")
            :result (val-of fork-id "/fork-result")
            :status (val-of fork-id "/fork-status")
            :trace (val-of fork-id "/fork-trace")}))))

(defn- fixed-connections
  "The decision-loop protocol edges (D3.a), plus write edges when present
   and one edge per callable piece (D3.b fixed half)."
  [roles callable]
  (vec
   (concat
    [["decide" "decision" "knowledge.read" "reference"]
     ["decide" "decision" "goal.verify" "candidate"]
     ["knowledge.read" "value" "decide" "view"]
     ["goal.verify" "reports" "decide" "view"]]
    (when (contains? roles "knowledge.write")
      [["decide" "decision" "knowledge.write" "reference"]
       ["knowledge.write" "value" "decide" "view"]])
    (for [[piece-id] callable]
      ["decide" "decision" piece-id "inputs"])
    (for [[piece-id] callable]
      [piece-id "outputs" "decide" "view"]))))

(defn materialize-agent
  "Binds agent `agent-id` in `db` to the pieces of `registry`
   (`{piece-id {:promises #{capability-id ...} :inputs [...] :outputs [...]}}`)
   through its declared `uses` propositions. Returns
   `{:agent agent-id :roles {role piece-id} :callable {piece-id piece}
    :connections [[src src-port dst dst-port] ...]}`.

   Raises `:legos.agent/unknown-piece` when a wired piece is not in the
   registry (or is the agent itself), and `:legos.agent/composition-role`
   when a required role does not bind exactly one piece, or more than one
   writer is wired."
  [db agent-id registry]
  (let [wired (uses-of db agent-id)]
    (doseq [piece-id wired]
      (when (or (= piece-id agent-id) (not (contains? registry piece-id)))
        (fail! :legos.agent/unknown-piece
               (str "a composed piece must bind a distinct, known executable node: " piece-id)
               {:piece piece-id :agent agent-id})))
    (let [used (select-keys registry wired)
          by-capability (fn [cap] (filter #(contains? (:promises (val %)) cap) used))
          roles (into {}
                      (for [role role-capabilities
                            :let [matches (by-capability role)]]
                        (do (when-not (= 1 (count matches))
                              (fail! :legos.agent/composition-role
                                     (str "expected exactly one 'uses' piece promising '" role "'")
                                     {:role role :agent agent-id :matches (count matches)}))
                            [role (key (first matches))])))
          role-ids (set (vals roles))
          remaining (apply dissoc used role-ids)
          writers (filter #(contains? (:promises (val %)) writer-capability) remaining)]
      (when (> (count writers) 1)
        (fail! :legos.agent/composition-role
               "expected at most one knowledge.write role"
               {:agent agent-id :matches (mapv key writers)}))
      (let [roles (if (seq writers)
                    (assoc roles writer-capability (key (first writers)))
                    roles)
            ;; callable = whatever remains after roles and the optional writer
            callable (if (seq writers)
                       (dissoc remaining (key (first writers)))
                       remaining)]
        {:agent agent-id
         :roles roles
         :callable callable
         :scopes (declared-scopes db agent-id)
         :connections (vec (concat (fixed-connections roles callable)
                                     (derived-connections callable)))}))))

(defn- derived-connections
  "Every type-compatible callable->callable pair (D3.b derived half): an
   output port connects to an input port of equal declared `:type`."
  [callable]
  (for [[src-id src] callable
        [dst-id dst] callable
        sport (:outputs src)
        iport (:inputs dst)
        :when (and (:type sport) (= (:type sport) (:type iport)))]
    [src-id (:name sport) dst-id (:name iport)]))
