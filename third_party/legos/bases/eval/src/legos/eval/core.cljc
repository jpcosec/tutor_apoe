(ns legos.eval.core
  "Suite de evaluacion viva del agente: tareas con presupuesto (pasos y
   tokens maximos por tarea) corridas contra un modelo real sobre UNA
   sesion Kimun residente, con criterio de exito chequeable por tarea
   (`:expect {:path [...] :equals v}` sobre el resultado del turno).

   Uso: `bb eval --provider anthropic --model <m> [--tasks resources/eval/tasks.edn]`
   Sale 0 solo si todas las tareas pasan. Esto reemplaza las pruebas
   ad-hoc en scripts sueltos: el presupuesto vive en las tareas y en el
   loop (max-steps/max-tokens/max-cost/max-seconds)."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [legos.jev.interface :as jev]
            [legos.loop.interface :as loop]
            [legos.providers.interface :as providers]
            [legos.records.interface :as records]
            [legos.registry.interface :as registry]
            [legos.turn.interface :as turn]
            [legos.world.interface :as world]))

(defn load-tasks
  "Reads an EDN tasks file (`[{:id :goal :agent-id :expect ...}]`)."
  [path]
  (edn/read-string (slurp (io/file (or path "resources/eval/tasks.edn")))))

(defn- get-path [v path]
  (reduce (fn [acc k]
            (cond (map? acc) (get acc k (get acc (keyword k)))
                  (sequential? acc) (when (integer? k) (nth acc k nil))
                  :else nil))
          v path))

(defn expect-met?
  "Whether `res` meets `task`'s expectation: by default a successful turn
   plus `:expect {:path [...] :equals v}`; `:contains` checks a substring
   of the value at :path; `:expect-failure true` expects any non-success
   (e.g. budget exhausted) instead. A task may also (or only) declare
   `:expect-events`, checked by `events-met?` over the record."
  [task res]
  (cond
    (:expect-failure task) (not= :success (:status res))
    (nil? (:expect task)) (= :success (:status res))
    (:contains (:expect task)) (and (= :success (:status res))
                                    (clojure.string/includes?
                                     (str (get-path (:result res) (:path (:expect task))))
                                     (str (:contains (:expect task)))))
    :else (and (= :success (:status res))
               (= (:equals (:expect task)) (get-path (:result res) (:path (:expect task)))))))

(defn- event-matches?
  "Whether event `e` matches matcher `m`: `:kind`, `:target` (the piece, or the
   piece an issue is about), `:code` (an issue code, as a string) and `:outputs`
   (a submap of the tool outputs)."
  [m e]
  (let [d (:data e)]
    (and (or (nil? (:kind m)) (= (:kind m) (:kind e)))
         (or (nil? (:target m)) (= (:target m) (:target d)))
         (or (nil? (:code m)) (= (:code m) (let [c (:code d)] (if (keyword? c) (subs (str c) 1) (str c)))))
         (or (nil? (:outputs m)) (= (:outputs m) (select-keys (:outputs d) (keys (:outputs m))))))))

(defn events-met?
  "Whether `events` contain the matchers of `expected` as an ordered subsequence:
   what the turn did, read from its record, not what the agent says it did."
  [expected events]
  (loop [ms (seq expected) es (seq events)]
    (cond (empty? ms) true
          (empty? es) false
          (event-matches? (first ms) (first es)) (recur (rest ms) (rest es))
          :else (recur ms (rest es)))))

(defn run-task
  "Runs one eval `task` over the resident `world`/`registry`. Returns
   `{:id :status :pass :result :steps :usage :machine-state}`."
  [world registry task & [{:keys [jev-policy jev-fn max-tokens max-cost max-seconds on-event]}]]
  (let [decide (:execute (get (registry/current registry) "piece.decide"))
        res (loop/run-agent {:db (world/db world)
                             :agent-def {:id (or (:agent-id task) "agent.zero")
                                         :max-steps (or (:max-steps task) 8)
                                         :fallback "sin resultado verificado"}
                             :registry registry
                             :driver (fn [view] (decide {} view))
                             :goal {:description (:goal task)
                                    :criteria (or (:criteria task)
                                                  [{:name "answer_present" :path ["answer"]
                                                    :operator :exists}])}
                             :jev-policy jev-policy
                             :jev-fn jev-fn
                             :max-tokens (or (:max-tokens task) max-tokens)
                             :max-cost (or (:max-cost task) max-cost)
                             ;; a task that runs out of time still ends in a record, not a kill
                             :max-seconds (or (:max-seconds task) max-seconds)
                             :context-window (:context-window task)
                             :reserve-tokens (:reserve-tokens task)
                             :keep-recent-events (:keep-recent-events task)
                             :machine? true
                             :ctx (cond-> {:world world :model (:model task) :provider (:provider task)}
                                    on-event (assoc :on-event on-event))})
        pass? (let [base (and (expect-met? task res)
                              (or (nil? (:expect-events task)) (events-met? (:expect-events task) (:events res)))
                              (or (not (:expect-compaction task))
                                  (boolean (some #(= "compaction" (:kind %)) (:events res)))))]
                (if (:xfail task) (not base) base))]
    {:id (:id task)
     :status (:status res)
     :pass (boolean pass?)
     :result (:result res)
     :steps (:steps res)
     :usage (:usage res)
     :machine-state (:machine-state res)
     :events-vec (:events res)
     :events (count (:events res))}))

(defn run-eval
  "Runs `tasks` sequentially over one resident world. Options:
   `:world`, `:registry`, `:llm-fn`, `:protocol`, `:jev-policy`,
   `:jev-fn`, `:max-tokens`, `:max-cost`, `:records-dir` (records per
   task when set). Returns `{:results [...] :passed n :total m :all-pass?}`."
  [{:keys [world registry llm-fn protocol jev-policy jev-fn max-tokens max-cost max-seconds on-event records-dir tasks model provider]
    :or {protocol :sexpr}}]
  (let [own-world? (nil? world)
        world-session (or world (world/open-world "."))
        reg (or registry (registry/open-registry {:world world-session
                                                  :llm-fn llm-fn
                                                  :protocol protocol
                                                  :fork-opts {:records-dir records-dir}}))
        dj (jev/default-jev)]
    (try
      (let [results (mapv (fn [task]
                            (let [r (run-task world-session reg (merge {:model model :provider provider} task)
                                              {:jev-policy (or jev-policy (jev/policy-for-agent (world/db world-session) (or (:agent-id task) "agent.zero")) (:policy dj))
                                               :jev-fn (or jev-fn (:jev-fn dj))
                                               :max-tokens max-tokens
                                               :max-cost max-cost
                                               :max-seconds max-seconds
                                               :on-event on-event})]
                              (when records-dir
                                (records/save-turn-record! records-dir (:agent-id task)
                                                           (:goal task)
                                                           {:status (:status r)
                                                            :result (:result r)
                                                            :events (:events-vec r)}))
                              r))
                          tasks)]
        {:results results
         :passed (count (filter :pass results))
         :total (count results)
         :all-pass? (boolean (every? :pass results))})
      (finally
        (when own-world? (world/close-world world-session))))))

(def default-effort
  "Effort for eval runs unless `--effort` says otherwise. At the model default
   Sonnet 5 thought 10-15 min per decision (apos-reflect never finished); at
   medium it passed in 471 s."
  "medium")

(defn llm-opts
  "Provider opts for the eval's `llm-fn`: `effort` or `default-effort`."
  [provider effort]
  {:provider provider :effort (or effort default-effort)})

(defn run-cli
  "CLI entry (`bb eval --provider <p> --model <m> [--tasks FILE]`):
   runs the suite with per-task budgets from the tasks file, prints one
   EDN line per task plus a summary, exit 0 iff all pass."
  [args]
  (if (some #{"--help" "-h"} args) (do (println "usage: bb eval --provider openrouter|google|anthropic|deepseek --model <m> [--tasks FILE] [--max-tokens N] [--max-cost USD] [--max-seconds S] [--effort low|medium|high|xhigh|max, default medium] [--trace]") 0)
  (let [tasks-file (second (drop-while #(not= "--tasks" %) args))
        clean (let [v (vec args) i (.indexOf v "--tasks")]
                (if (and (>= i 0) (< (inc i) (count v)))
                  (vec (concat (subvec v 0 i) (subvec v (+ i 2))))
                  v))
        trace? (some #{"--trace"} clean)
        clean (vec (remove #{"--trace"} clean))
        {:keys [provider model protocol max-tokens max-cost max-seconds effort]} (turn/parse-args clean)]
    (if (nil? model)
      (do (println "usage: bb eval --provider openrouter|google|anthropic|deepseek --model <m> [--tasks resources/eval/tasks.edn] [--max-tokens N] [--max-cost USD]")
          2)
      (try
        (let [tasks (load-tasks tasks-file)
              {:keys [results passed total all-pass?]}
              (run-eval {:llm-fn (providers/llm-fn-for-model model (llm-opts provider effort))
                         :protocol (or protocol :sexpr)
                         :tasks tasks
                         :max-tokens max-tokens
                         :max-cost max-cost
                         :max-seconds max-seconds
                         ;; --trace: each loop event to stderr as it happens
                         :on-event (when trace?
                                     (fn [ev] (binding [*out* *err*]
                                                (println (subs (pr-str ev) 0 (min 400 (count (pr-str ev))))))))
                         :records-dir "runs/records"
                         :model model :provider provider})]
          (doseq [r results] (prn (dissoc r :events-vec)))
          (prn {:summary {:passed passed :total total :all-pass? all-pass?}})
          (if all-pass? 0 1))
        (catch #?(:clj Throwable :cljs js/Error) e
          (println (str "✗ " (:type (ex-data e)) ": " (ex-message e)))
          2)))))
  )
