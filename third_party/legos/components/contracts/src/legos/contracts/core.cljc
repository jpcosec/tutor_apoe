(ns legos.contracts.core
  "Contratos del loop de decision de agent.zero: vocabulario cerrado de acciones y
   validacion de la forma de cada Decision.

   El vocabulario es deliberadamente cerrado: el gate de Jev es un test de
   pertenencia por nombre de accion, y sinonimos libres lo volverian
   inefectivo como control de autorizacion. Ensanchar el vocabulario debilita
   autorizacion, no extiende capacidad.")

(def decision-actions
  "The decision vocabulary; single source of truth for dispatch and Jev policy."
  ["read" "write" "act" "verify"])

(defn- invalid!
  "Raises `ex-info` with `:type :legos/decision-invalid` and `data`."
  [msg data]
  (throw (ex-info msg (assoc data :type :legos.decision/invalid))))

(defn validate-decision
  "Validates one Decision map `{:action :target :inputs :bindings :outputs}`
   against the closed per-action contract. Returns the decision unchanged when
   valid; raises `:legos.decision/invalid` otherwise."
  [{:keys [action target inputs bindings outputs] :as decision}]
  (when-not (contains? (set decision-actions) action)
    (invalid! (str "unknown decision action: " (pr-str action)) {:action action}))
  (cond
    (= action "verify")
    (when (or (some? target) (seq inputs) (seq bindings))
      (invalid! "verify accepts only outputs" {:action action}))

    (or (nil? target) (empty? (str target)))
    (invalid! (str action " requires a target") {:action action})

    (seq outputs)
    (invalid! (str action " cannot propose outputs") {:action action})

    (contains? #{"read" "write"} action)
    (when (or (seq inputs) (seq bindings))
      (invalid! (str action " accepts only a target") {:action action}))

    (and (= action "act")
         (seq (clojure.set/intersection (set (keys inputs)) (set (keys bindings)))))
    (invalid! "a tool input cannot have both a literal and a binding" {:action action})

    :else nil)
  decision)
