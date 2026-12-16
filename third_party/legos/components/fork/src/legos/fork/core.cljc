(ns legos.fork.core
  "Forks: sub-turnos delegados con resultado comprimido.

   Un fork es `act` sobre la pieza `piece.fork`: el padre delega un
   sub-goal y recibe SOLO un resumen determinista —goal, respuesta,
   refs leídas/escritas, rechazos, pasos y el id del record con el
   trace crudo— nunca los eventos del hijo. El recorrido completo
   queda persistido (record EDN + proposiciones `legos.onto/fork-*`
   en el grafo); 'entrar' a un fork es leer su término/fork-result y,
   si hace falta, su record.

   El contexto completo deja de ser el stream de eventos: es el grafo
   direccionable (estado vigente, árbol de forks con resúmenes,
   refs visitadas) proyectado a la vista del loop, expandible bajo
   demanda vía `read`."
  (:require
            [legos.agent.interface :as agent]
            [legos.loop.interface :as loop]
            [legos.records.interface :as records]
            [legos.world.interface :as world]))

(defn new-fork-id
  "A fresh fork term id: `fork-<uuid8>`. "
  []
  (str "fork-" (subs (str (java.util.UUID/randomUUID)) 0 8)))

(defn- getk [m k] (if (map? m) (let [v (get m k)] (if (some? v) v (get m (name k))))))

(defn fork-summary
  "Deterministic compression of a finished child turn `res` for `goal`:
   what was asked, what came back, what it touched —never the trace."
  [fork-id goal res]
  (let [events (:events res)
        refs-of (fn [kind] (vec (keep #(when (= kind (:kind %))
                                         (or (get-in % [:data :reference])
                                             (get-in % [:data :target])))
                                      events)))
        rejected (vec (keep #(when (= "jev_rejected" (:kind %)) (get-in % [:data :decision]))
                            events))]
    {:fork-id fork-id
     :goal goal
     :status (:status res)
     :answer (:result res)
     :summary (str goal " -> " (pr-str (or (:result res) (:fallback res) (:status res))))
     :refs-read (refs-of "knowledge_read")
     :refs-written (refs-of "knowledge_write")
     :rejected-count (count rejected)
     :steps (count events)
     :machine-state (:machine-state res)}))

(defn- persist-fork!
  "Asserts the fork's graph record (parent, goal, compressed result,
   status, trace record id) when `world` is a live Kimun session."
  [world fork-id parent-agent-id goal summary record-path]
  (when (and world (map? world) (:state world))
    (let [ops (cond-> [{:op :assert :r "legos.onto/fork-of" :a {:term fork-id}
                        :b {:term parent-agent-id} :context "legos.runtime"
                        :how :declared :at nil}
                       {:op :assert :r "legos.onto/fork-goal" :a {:term fork-id}
                        :b goal :context "legos.runtime" :how :declared :at nil}
                       {:op :assert :r "legos.onto/fork-result" :a {:term fork-id}
                        :b (subs (:summary summary) 0 (min 500 (count (:summary summary))))
                        :context "legos.runtime" :how :declared :at nil}
                       {:op :assert :r "legos.onto/fork-status" :a {:term fork-id}
                        :b (str (:status summary)) :context "legos.runtime"
                        :how :declared :at nil}]
              record-path (conj {:op :assert :r "legos.onto/fork-trace" :a {:term fork-id}
                                 :b (str record-path) :context "legos.runtime"
                                 :how :declared :at nil}))]
      (world/transact world ops))))

(defn forks-of
  "Compressed fork summaries delegated by `parent-agent-id` (see
   `legos.agent.interface/forks-of`)."
  [db parent-agent-id]
  (agent/forks-of db parent-agent-id))

(defn run-fork
  "Runs one delegated sub-turn and returns its compressed summary.
   `opts`: `:registry` (required), `:db`, `:world`, `:driver` (defaults\n   to the registry decide piece), `:agent-id`, `:parent-agent-id`,\n   `:records-dir`, `:jev-policy`, `:jev-fn`, `:caller-grants`,\n   `:max-depth`, `:depth` (current nesting, from ctx), `:ctx`."
  [{:keys [registry db world driver agent-id parent-agent-id records-dir
           jev-policy jev-fn caller-grants max-depth] :or {max-depth 2}}
   ctx {:keys [goal max-steps]}]
  (let [depth (or (:fork-depth ctx) 0)
        max-depth (or max-depth 2)]
    (when (> depth max-depth)
      (throw (ex-info "fork nesting depth exceeded"
                      {:type :legos.fork/max-depth :depth depth :max-depth max-depth})))
    (let [fork-id (new-fork-id)
          decide (or driver (fn [view] ((:execute (get registry "piece.decide")) {} view)))
          res (loop/run-agent {:db db
                               :agent-def {:id (or agent-id parent-agent-id "agent.zero")
                                           :max-steps (or max-steps 8)
                                           :fallback "El fork no llegó a un resultado verificado."}
                               :registry registry
                               :driver decide
                               :goal {:description goal
                                      :criteria [{:name "answer_present" :path ["answer"]
                                                  :operator :exists}]}
                               :caller-grants caller-grants
                               :jev-policy jev-policy
                               :jev-fn jev-fn
                               :machine? true
                               :ctx (assoc ctx :world world :fork-depth (inc depth))})
          summary (fork-summary fork-id goal res)
          record (when records-dir
                   (records/save-turn-record! records-dir (or agent-id parent-agent-id "agent.zero")
                                              {:fork fork-id :goal goal} (dissoc res :execution-id)))]
      (persist-fork! world fork-id (or parent-agent-id agent-id "agent.zero")
                     goal summary (:record-path record))
      ;; :record is the id a reflection cites as evidence (lego.encapsulate): the agent
      ;; reads it here instead of deducing it from a file name
      (cond-> (assoc summary :record-path (:record-path record))
        record (assoc :record (:execution-id record))))))

(defn execute
  "The `fork` lego. Inputs: `goal` (string, required), optional `agent-id`
   and `max-steps`. Options come from `ctx :fork-opts` (the `run-fork` opts
   minus `registry`: `:db`, `:driver`, `:records-dir`, `:jev-policy`,
   `:caller-grants`, `:max-depth`...); `ctx :registry` is the registry (map or
   atom) the child turn runs over, `ctx :world` the live graph."
  [ctx inputs]
  (let [{:keys [db driver agent-id parent-agent-id records-dir jev-policy jev-fn
                caller-grants max-depth] :as opts} (:fork-opts ctx)
        world (:world ctx)
        reg (let [r (or (:registry opts) (:registry ctx))] (if (instance? clojure.lang.IDeref r) @r r))
        max-steps (let [v (or (get inputs "max-steps") (:max-steps inputs))]
                    (when (number? v) (int v)))]
    {"fork" (run-fork {:registry reg
                       :db (or db (when world (world/db world)))
                       :world world
                       :driver driver
                       :agent-id (or (getk inputs :agent-id) agent-id)
                       :parent-agent-id parent-agent-id
                       :records-dir records-dir
                       :jev-policy jev-policy
                       :jev-fn (or jev-fn (:jev-fn ctx))
                       :caller-grants caller-grants
                       :max-depth max-depth}
                      ctx
                      {:goal (or (getk inputs :goal) "")
                       :max-steps max-steps})}))
