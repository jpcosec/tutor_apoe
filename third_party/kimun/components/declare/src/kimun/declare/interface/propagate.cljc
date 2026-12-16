(ns kimun.declare.interface.propagate
  "Public interface of the `declare` component sub-namespace `propagate`: delegating wrappers over `kimun.declare.propagate` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.declare.propagate :as impl]))

(defn propagation-plan "Delegates to `kimun.declare.propagate/propagation-plan`; see the component interface." [& args] (apply impl/propagation-plan args))
