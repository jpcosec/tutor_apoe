(ns legos.loop.core
  "El loop de decision de agent.zero; en cada paso `decide` (driver LLM prompt o sexpr,
   inyectado como `driver`) propone una Decision; el vocabulario es cerrado
   (`legos.contracts`), Jev puede vetarla (`legos.jev`), y el loop despacha:

     read   -> pieza knowledge.read, autorizada por grants de lectura
     write  -> pieza knowledge.write, autorizada por grants de escritura
     act    -> una pieza callable compuesta, con inputs literales o
               bindings a outputs de pasos anteriores
     verify -> pieza goal.verify contra los criterios del goal; si pasa,
               el turno termina en exito; si no, el reporte vuelve como
               observacion y el loop sigue explorando

   Explorar no es una accion mas: es la secuencia de lecturas y actos que
   este loop encadena hasta que `verify` pasa o se agota el presupuesto.
   Todo rechazo (decision invalida, Jev, grant denegado, tool ausente)
   queda como evento y el loop continua: el driver ve el rechazo como
   observacion y puede corregir."
  (:require [legos.agent.interface :as agent]
            [legos.compose.interface :as compose]
            [legos.contracts.interface :as contracts]
            [legos.grants.interface :as grants]
            [legos.jev.interface :as jev]
            [legos.llm.interface :as llm]
            [legos.output.interface :as output]
            [legos.providers.interface :as providers]
            [legos.records.interface :as records]
            [legos.world.interface :as world]
            [kimun.scxml.interface :as sm]))

(defn- legos-issue?
  "True when `e` is an `ex-info` whose `:type` lives in the `legos.*` domain."
  [e]
  (let [t (:type (ex-data e))]
    (boolean (and (keyword? t)
                  (let [ns (namespace t)] (or (= "legos" ns) (clojure.string/starts-with? ns "legos.")))))))

(defn- port-views
  "The ports of a piece as the driver sees them: `{:name :type}`, and for a declared structure
   (record or list) `:type` is its name and `:shape` its fields, required or optional (`name?`), and items."
  [ports]
  (vec (for [{:keys [type] :as p} ports]
         (if (string? type)
           p
           (assoc p :type (compose/type-label type) :shape (compose/type-shape type))))))

(defn- safe-execute
  "Runs a piece `:execute` fn; any domain failure (`ex-info` —ours or the
   backend's, e.g. Kimun's `:graph/undeclared-relation`) becomes an
   `{:issue ...}` observation the driver can recover from, instead of
   aborting the turn. Non-domain throwables (bugs) still propagate."
  [piece ctx inputs]
  (try
    ;; the piece never receives inputs that do not fit its declared types (PLAN 24)
    (compose/check-inputs! (:id piece) (:inputs piece) inputs)
    {:ok (llm/with-usage-sink (:usage-sink ctx) (fn [] ((:execute piece) ctx inputs)))}
    (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
      {:issue (cond-> {:code (or (:type (ex-data e)) :legos.loop/piece-error)
                       :message (ex-message e)}
                ;; a rejected reflection travels whole into the record: the agent can read it back later
                (:reflection (ex-data e)) (assoc :reflection (:reflection (ex-data e))))})))

(defn- fit-documents
  "The longest head+tail selection of `docs` whose printed size fits in
   `max-bytes` (the shared output budget). Keeps the head and the tail because
   append-only stores put the newest facts (a fresh write read back) at the end."
  [docs max-bytes]
  (loop [n (count docs)]
    (let [half (quot n 2)
          shown (vec (concat (take half docs) (take-last (- n half) docs)))]
      (if (or (<= n 1) (<= (count (pr-str shown)) max-bytes))
        shown
        (recur (dec n))))))

(defn- truncate-event
  "The LLM-facing form of one event: a `documents` list larger than the shared
   output budget (`legos.output.interface/budget`, by bytes, not by count) is cut
   to what fits, keeping totals and saying how to see the rest. The raw event
   keeps every document. (A fixed cap of 30 documents silently hid facts once
   agent.zero had 53 propositions and broke the counting tasks live.)"
  [{:keys [data] :as event}]
  (let [value (or (:value data) (get data "value"))
        docs (when (map? value) (or (:documents value) (get value "documents")))
        max-bytes (:max-bytes output/budget)]
    (if (and (sequential? docs) (> (count (pr-str docs)) max-bytes))
      (let [shown (fit-documents (vec docs) max-bytes)
            hint (str (- (count docs) (count shown)) " of " (count docs)
                      " documents hidden from the middle; read a narrower target to see them")
            shown-value (if (contains? value :documents)
                          (assoc value :documents shown :documents-shown (count shown)
                                 :documents-total (count docs) :documents-hint hint)
                          (assoc value "documents" shown "documents_shown" (count shown)
                                 "documents_total" (count docs) "documents_hint" hint))]
        (assoc event :data (if (contains? data :value)
                             (assoc data :value shown-value)
                             (assoc data "value" shown-value))))
      event)))

(defn- registry-of
  "The registry map of `r`: a plain map, or a deref-able (atom) that tools
   defined during the turn update."
  [r]
  (if (instance? clojure.lang.IDeref r) @r r))

(defn- machine-initial-state
  "The agent's standing `legos.onto/state` term in `db` (via `sm/standing`,
   so superseded props from earlier turns are skipped), else the machine's
   initial state (`legos.onto/received`)."
  [db agent-id]
  (let [standing (first (filter #(and (= "legos.onto/state" (:r %))
                                      (= {:term agent-id} (:a %)))
                                (try (sm/standing db)
                                     (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) _
                                       (:propositions db)))))]
    (or (:term (:b standing)) "legos.onto/received")))

(defn- apply-machine-mutation!
  "Persists a taken transition's state mutation into the live session
   (replace-proposition, append-only), when `world` is a Kimun session."
  [world t]
  (when (and world (map? world) (:state world))
    (doseq [{:keys [property node values replaces]} (:mutations t)
            :when (= "legos.onto/state" property)]
      (world/transact world [(cond-> {:op :assert :r property :a {:term node}
                                      :b (first values) :context "legos.runtime"
                                      :how :declared :at nil}
                               (seq replaces) (assoc :replaces (first replaces)))]))))

(defn- decision-sig
  "Stable signature of one Decision for repeat detection."
  [decision]
  (pr-str [(:action decision) (:target decision) (:inputs decision)
           (:bindings decision) (:outputs decision)]))

(defn run-agent
  "Runs one agent turn. Options:

     :db            graph propositions containing the agent's `uses` wiring
     :agent-def     {:id :read [...] :write [...] :max-steps n :fallback s}
     :registry      {piece-id piece-map} (each with `:promises` and `:execute`)
     :driver        (fn [view] decision-map) — the `decide` implementation
     :goal          {:criteria [...] :required-tools [...] :ordered-tools [...]}
     :caller-grants {:read #{...} :write #{...}} or nil (declaration only)
     :jev-policy    JevPolicyDoc map or nil
     :jev-fn        (fn [policy decision ctx] JevResult) — the bounded driver
     :machine?      drive the declared SCXML machine (state in the view,
                    transitions as events, state prop persisted)
     :machine-id    machine term (default legos.machine/AgentMachine)
     :ctx           extra execution context (e.g. {:world session})

   Returns `{:status :success :result candidate :events [...]}` when
   `verify` passes, or `{:status :failed :reason :budget-exhausted
   :fallback s :events [...]}` when the step budget runs out. With
   `:machine?`, both carry `:machine-state` (final SCXML state term)."
  [{:keys [db agent-def registry driver goal caller-grants jev-policy jev-fn ctx machine? machine-id
           max-tokens max-cost max-seconds cancel-flag context-window reserve-tokens keep-recent-events]
    :or {ctx {} machine? false machine-id "legos.machine/AgentMachine"
         reserve-tokens 16384 keep-recent-events 12}}]
  (let [agent-id (:id agent-def)
        {:keys [roles callable scopes]} (agent/materialize-agent db agent-id (registry-of registry))
        read-scopes (or (:read agent-def) (:read scopes))
        write-scopes (or (:write agent-def) (:write scopes))
        read-piece (get (registry-of registry) (get roles "knowledge.read"))
        write-piece (get (registry-of registry) (get roles "knowledge.write"))
        verify-piece (get (registry-of registry) (get roles "goal.verify"))
        max-steps (or (:max-steps agent-def) 24)
        events (atom [])
        outputs-by-step (atom {})
        read-refs (atom [])
        rejected-sigs (atom {})
        read-cache (atom {})
        write-gen (atom 0)
        compacted-upto (atom 0)
        ;; Contratos reales de cada pieza compuesta: el driver nunca debe inventar puertos.
        contracts-of (fn [callable]
                       (vec (for [[pid piece] (merge (select-keys (registry-of registry) (vals roles))
                                                     callable)]
                              {:id pid
                               ;; primitive (code lego) | composition (a Process of other legos)
                               :kind (or (:kind piece) "primitive")
                               :promises (vec (:promises piece))
                               :inputs (port-views (:inputs piece))
                               :outputs (port-views (:outputs piece))
                               ;; la vista se deriva de la declaracion del lego (grafo + SelfDoc)
                               :purpose (:purpose piece)
                               :responsibilities (vec (:responsibilities piece))
                               :does-not (vec (:does-not piece))
                               :effects (vec (sort (:effects piece)))
                               :invalid (:invalid piece)})))
        callable-box (atom callable)
        tool-contracts-box (atom (contracts-of callable))
        world-session (:world ctx)
        live? (boolean (and world-session (map? world-session) (:state world-session)))
        execution-id (or (:execution-id ctx) (records/new-execution-id))
        activity-sink (or (:activity-sink ctx) (atom []))
        activities-from (count @activity-sink)
        usage-sink (atom [])
        started-at (System/currentTimeMillis)
        ctx (assoc ctx :usage-sink usage-sink :execution-id execution-id
                       :activity-sink activity-sink :agent-id agent-id
                       :read-hashes (or (:read-hashes ctx) (atom {})))
        context-window (or context-window
                           (providers/context-window (:provider ctx) (:model ctx) 200000))
        ;; callers (eval) pass these keys explicitly as nil; `:or` does not
        ;; cover a present nil, so the defaults are applied here
        reserve-tokens (or reserve-tokens 16384)
        keep-recent-events (or keep-recent-events 12)
        machine-state (atom (when machine? (machine-initial-state db agent-id)))]
    (letfn [(refresh-tools! []
              ;; tools defined (or undone) during the turn change the graph and
              ;; the registry: recompute the callable set before each decision
              (when live?
                (try (let [m (agent/materialize-agent (world/db world-session) agent-id (registry-of registry))]
                       (reset! callable-box (:callable m))
                       (reset! tool-contracts-box (contracts-of (:callable m))))
                     (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) _ nil))))
            (finish [m]
              (assoc m :execution-id execution-id
                     :activities (vec (drop activities-from @activity-sink))))
            (emit! [step kind data]
              (let [ev {:step step :kind kind :data data}]
                (swap! events conj ev)
                (when-let [f (:on-event ctx)] (f ev))))
            (machine-attempt! [step event-name]
              (when machine?
                (let [mdb (if (and world-session (map? world-session) (:state world-session))
                            (world/db world-session)
                            db)
                      t (try (sm/transition mdb machine-id agent-id event-name)
                             (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) _ nil))]
                  (when (:allowed? t)
                    (apply-machine-mutation! world-session t)
                    (reset! machine-state (:target t))
                    (emit! step "machine_transition"
                           {:event event-name :from (:from t) :to (:target t)
                            :machine machine-id})))))
            (usage-totals []
              (let [in (reduce + 0 (map #(or (:input %) 0) @usage-sink))
                    out (reduce + 0 (map #(or (:output %) 0) @usage-sink))]
                {:input in :output out :total (+ in out)
                 :cost (reduce + 0.0 (map #(or (providers/estimate-cost (:provider %) (:model %)
                                                                          {:input (:input %)
                                                                           :output (:output %)})
                                             0.0)
                                          @usage-sink))}))
            (budget-blown []
              (let [max-seconds (or max-seconds (:max-seconds agent-def))]
                (cond
                  (and cancel-flag @cancel-flag) :cancelled
                  (and max-seconds (> (- (System/currentTimeMillis) started-at)
                                      (* 1000 max-seconds))) :time
                :else (let [{:keys [total cost]} (usage-totals)]
                        (cond (and max-tokens (> total max-tokens)) :tokens
                              (and max-cost (> cost max-cost)) :cost
                              :else nil)))))
            (compacted-events [step]
              ;; Pi-style compaction policy (reserve + keep-recent), our
              ;; mechanism: deterministic summary event + recent tail. The
              ;; summary is also emitted into the real event stream (once per
              ;; newly dropped batch) so the record shows compaction happened.
              (let [evs @events
                    est (quot (count (pr-str evs)) 4)]
                (if (and (> (count evs) keep-recent-events)
                         (> est (- context-window reserve-tokens)))
                  (let [dropped (- (count evs) keep-recent-events)
                        kept (vec (take-last keep-recent-events evs))
                        dropped-evs (vec (take dropped evs))
                        summary {:dropped dropped
                                 :kinds (frequencies (map :kind dropped-evs))
                                 :refs-read (vec (keep #(get-in % [:data :reference]) dropped-evs))
                                 :refs-written (vec (keep #(when (= "knowledge_write" (:kind %))
                                                             (get-in % [:data :reference]))
                                                          dropped-evs))}]
                    (when (> dropped @compacted-upto)
                      (emit! step "compaction" summary)
                      (reset! compacted-upto dropped))
                    (conj [{:step step :kind "compaction" :data summary}] kept))
                  evs)))
            (view [step]
              {:step step
               :remaining-steps (+ 1 (- max-steps step))
               :goal goal
               :agent agent-def
               :state (or @machine-state "running")
               :events (mapv truncate-event (compacted-events step))
               :visited {:read (vec (keys @read-cache))
                         :rejected-decisions (vec (keys @rejected-sigs))}
               :forks (agent/forks-of (if (and world-session (map? world-session) (:state world-session))
                                        (world/db world-session)
                                        db)
                                      agent-id)
               :knowledge {:read read-scopes
                           :write write-scopes
                           :callable (vec (keys @callable-box))
                           ;; Contratos reales de cada pieza: el driver nunca debe inventar puertos.
                           :tools @tool-contracts-box}})]
      (machine-attempt! 0 "prepare")
      (machine-attempt! 0 "invoke")
      (loop [step 1]
        (refresh-tools!)
        (if (or (> step max-steps) (budget-blown))
          (let [blown (budget-blown)]
            (machine-attempt! step (if (= :cancelled blown) "cancel" "reject"))
            (finish
             {:status (if (= :cancelled blown) :cancelled :failed)
              :reason (if (= :cancelled blown) :cancelled :budget-exhausted)
              :budget-kind blown
              :usage (usage-totals)
              :fallback (:fallback agent-def) :events @events
              :machine-state @machine-state}))
          (let [decision (try (llm/with-usage-sink usage-sink (fn [] (driver (view step))))
                              (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
                                (if (legos-issue? e)
                                  {:__issue {:code (:type (ex-data e)) :message (ex-message e)}}
                                  (throw e))))]
            (cond
              (:__issue decision)
              (do (emit! step "decision_failed" (:__issue decision))
                  (recur (inc step)))

              :else
              (let [verdict (try (contracts/validate-decision decision)
                                 (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
                                   {:__invalid (ex-message e)}))
                    sig (decision-sig decision)
                    repeat-blocked? (and (not (:__invalid verdict))
                                         (contains? @rejected-sigs sig))
                    jev-rejected (when (and (not (:__invalid verdict))
                                            (not repeat-blocked?)
                                            jev-policy jev-fn
                                            (jev/gated-action? jev-policy (:action decision)))
                                   (try (llm/with-usage-sink usage-sink (fn [] (jev/gate jev-policy decision jev-fn
                                                   {:agent agent-def
                                                   :tools @tool-contracts-box
                                                   :relations (vec (sort (filter #(clojure.string/starts-with? % "legos.onto/")
                                                                             (keys (:relations db)))))
                                                   :read-scopes read-scopes
                                                   :write-scopes write-scopes
                                                   :callable (vec (keys @callable-box))})))
                                        false
                                        (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
                                          (when (= :legos.jev/rejected (:type (ex-data e)))
                                            (emit! step "jev_rejected"
                                                   {:error (ex-message e)
                                                    :decision decision
                                                    :choice (:choice (ex-data e))
                                                    :certainty (:certainty (ex-data e))}))
                                          true)))]
                (cond
                  (:__invalid verdict)
                  (do (emit! step "decision_invalid" {:error (:__invalid verdict)})
                      (recur (inc step)))

                  repeat-blocked?
                  (do (emit! step "repeat_blocked"
                             {:signature sig :action (:action decision)
                              :note "this exact decision was already rejected; change it or verify"})
                      (recur (inc step)))

                  jev-rejected
                  (do (swap! rejected-sigs assoc sig true)
                      (recur (inc step)))

                  :else
                  (case (:action decision)
                    "read"
                    (let [target (:target decision)
                          auth (try (grants/authorize! :read read-scopes
                                                       (:read caller-grants) target)
                                    (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
                                      {:__denied (ex-message e)}))]
                      (if (:__denied auth)
                        (do (swap! rejected-sigs assoc sig true)
                            (emit! step "grant_denied" {:error (:__denied auth) :target target})
                            (recur (inc step)))
                        (let [cached (get @read-cache target)]
                          (if (and cached (= (:gen cached) @write-gen))
                            ;; misma lectura sin escritura intermedia: nada nuevo que aprender;
                            ;; bloquearla fuerza progreso (verify/act/write) en vez de quemar pasos
                            (do (emit! step "repeat_blocked"
                                       {:signature sig :action "read" :target target
                                        :note "already read this turn and nothing changed; use the earlier documents in events"})
                                (recur (inc step)))
                            (let [{:keys [ok issue]} (safe-execute read-piece ctx {:target target})]
                              (if issue
                                (do (emit! step "issue" (assoc issue :target target))
                                    (recur (inc step)))
                                (do (swap! read-refs conj target)
                                    (swap! read-cache assoc target {:value ok :gen @write-gen})
                                    (swap! outputs-by-step assoc step {"value" ok})
                                    (emit! step "knowledge_read"
                                           {:reference target :value ok})
                                    (machine-attempt! step "observe")
                                    (recur (inc step)))))))))

                    "write"
                    (let [target (:target decision)
                          auth (try (grants/authorize! :write write-scopes
                                                       (:write caller-grants) target)
                                    (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
                                      {:__denied (ex-message e)}))]
                      (cond
                        (:__denied auth)
                        (do (swap! rejected-sigs assoc sig true)
                            (emit! step "grant_denied" {:error (:__denied auth) :target target})
                            (recur (inc step)))

                        (nil? write-piece)
                        (do (emit! step "issue" {:code :legos.loop/no-writer
                                                  :target target})
                            (recur (inc step)))

                        :else
                        (let [{:keys [ok issue]} (safe-execute write-piece ctx {:target target})]
                          (if issue
                            (do (emit! step "issue" (assoc issue :target target))
                                (recur (inc step)))
                            (do (swap! write-gen inc)
                                (swap! outputs-by-step assoc step {"value" ok})
                                (emit! step "knowledge_write"
                                       {:reference target :value ok})
                                (machine-attempt! step "observe")
                                (recur (inc step)))))))

                    "act"
                    (let [target (:target decision)
                          piece (get @callable-box target)]
                      (if-not piece
                        (do (emit! step "issue" {:code :legos.loop/unknown-tool
                                                  :target target})
                            (recur (inc step)))
                        (let [inputs (into {}
                                           (compose/resolve-bindings (:inputs decision)
                                                            (:bindings decision)
                                                            @outputs-by-step))
                              step-sink (atom [])
                              {:keys [ok issue]} (safe-execute piece (assoc ctx :step-sink step-sink) inputs)]
                          ;; a composed lego runs its steps as child executions: each one is an event
                          (doseq [child @step-sink] (emit! step "tool_step" child))
                          (if issue
                            (do (emit! step "issue" (assoc issue :target target))
                                (recur (inc step)))
                            (do (swap! outputs-by-step assoc step ok)
                                (emit! step "tool"
                                       {:target target :inputs inputs :outputs ok})
                                (machine-attempt! step "observe")
                                (recur (inc step)))))))

                    "verify"
                    (let [candidate (:outputs decision)]
                      (machine-attempt! step "observe")
                      (machine-attempt! step "propose")
                      (let [{:keys [ok issue]} (safe-execute
                                              verify-piece ctx
                                              {:candidate candidate
                                               :goal goal
                                               :read-refs @read-refs
                                               :events @events})]
                      (cond
                        issue (do (emit! step "issue" issue)
                                  (recur (inc step)))
                        (:passed ok)
                        (do (machine-attempt! step "accept")
                            (finish
                             {:status :success :result candidate
                              :events (conj @events {:step step :kind "goal_check"
                                                      :data {:passed true
                                                             :reports (:reports ok)}})
                              :steps step
                              :usage (usage-totals)
                              :machine-state @machine-state}))
                        :else (do (emit! step "goal_check"
                                         {:passed false :reports (:reports ok)
                                          :candidate candidate})
                                  (recur (inc step))))))))))))))
))
