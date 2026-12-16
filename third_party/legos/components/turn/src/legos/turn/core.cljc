(ns legos.turn.core
  "Entrypoint ejecutable de un turno de agente: abre el mundo Kimun del
   proyecto una vez, arma el registry con el proveedor elegido, materializa
   el agente desde sus declaraciones y corre `legos.loop.interface/run-agent`.

   Uso (bb task): `bb agent --provider openrouter --model <m> --goal \"...\"`
   El goal CLI trae un unico criterio ejecutable (`answer` existe en el
   candidato); goals estructurados se pasan por API con `:goal` completo."
  (:require [clojure.string :as str]
            [legos.jev.interface :as jev]
            [legos.providers.interface :as providers]
            [legos.records.interface :as records]
            [legos.loop.interface :as loop]
            [legos.registry.interface :as registry]
            [legos.world.interface :as world]))

(defn parse-args
  "Parses `[--provider P --model M --agent ID] goal text...` into an opts
   map. The goal is every remaining argument joined with spaces."
  [args]
  (loop [args (seq args) opts {:provider :openrouter :agent-id "agent.zero"}]
    (if-not args
      opts
      (case (first args)
        "--provider" (recur (nnext args) (assoc opts :provider (keyword (second args))))
        "--model" (recur (nnext args) (assoc opts :model (second args)))
        "--agent" (recur (nnext args) (assoc opts :agent-id (second args)))
        "--protocol" (recur (nnext args) (assoc opts :protocol (keyword (second args))))
        "--records" (recur (nnext args) (assoc opts :records-dir (second args)))
        "--max-tokens" (recur (nnext args) (assoc opts :max-tokens (Long/parseLong (second args))))
        "--effort" (recur (nnext args) (assoc opts :effort (second args)))
        "--max-cost" (recur (nnext args) (assoc opts :max-cost (Double/parseDouble (second args))))
        "--max-seconds" (recur (nnext args) (assoc opts :max-seconds (Long/parseLong (second args))))
        (assoc opts :goal-text (str/join " " (cons (first args) (rest args))))))))

(defn run-turn
  "Runs one turn over the project at `:root` (default \".\"). Options:
   `:provider`, `:model`, `:agent-id`, `:goal-text` or `:goal`,
   `:protocol`, `:llm-opts`, `:fallback`. Returns the loop result map;
   the world session is closed before returning."
  [{:keys [root provider model agent-id goal-text goal protocol llm-opts fallback jev-policy jev-fn jev? records-dir max-tokens max-cost max-seconds cancel-flag]
    :or {root "." provider :openrouter agent-id "agent.zero" protocol :sexpr jev? true records-dir "runs/records"
         fallback "No llegué a un resultado verificado para este objetivo dentro del presupuesto de decisiones. No lo doy por resuelto."}}]
  (let [llm-fn (providers/llm-fn-for-model model (assoc (or llm-opts {}) :provider provider))
        world-session (world/open-world root)]
    (try
      (let [reg (registry/open-registry {:world world-session
                                         :llm-fn llm-fn
                                         :protocol protocol
                                         :fork-opts {:records-dir records-dir}})
            decide (:execute (get @reg "piece.decide"))
            default-jev (when jev? (jev/default-jev))
            graph-policy (jev/policy-for-agent (world/db world-session) agent-id)]
        (let [res (loop/run-agent {:db (world/db world-session)
                         :agent-def {:id agent-id :max-steps 24 :max-seconds 300 :fallback fallback}
                         :registry reg
                         :driver (fn [view] (decide {} view))
                         :goal (or goal {:description goal-text
                                         :criteria [{:name "answer_present"
                                                     :path ["answer"]
                                                     :operator :exists}]})
                         :jev-policy (or jev-policy graph-policy (:policy default-jev))
                         :jev-fn (or jev-fn (:jev-fn default-jev))
                         :machine? true
                         :max-tokens max-tokens :max-cost max-cost :max-seconds max-seconds
                         :cancel-flag cancel-flag
                         :ctx {:world world-session :model model :provider provider :records-dir records-dir}})]
          (records/save-turn-record! records-dir agent-id (or goal goal-text) res)
          res))
      (finally
        (world/close-world world-session)))))
