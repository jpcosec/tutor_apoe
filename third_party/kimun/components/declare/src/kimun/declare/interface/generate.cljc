(ns kimun.declare.interface.generate
  "Public interface of the `declare` component sub-namespace `generate`: delegating wrappers over `kimun.declare.generate` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.declare.generate :as impl]))

(defn forbidden "Delegates to `kimun.declare.generate/forbidden`; see the component interface." [& args] (apply impl/forbidden args))

(defn preview "Delegates to `kimun.declare.generate/preview`; see the component interface." [& args] (apply impl/preview args))

(defn reversibility "Delegates to `kimun.declare.generate/reversibility`; see the component interface." [& args] (apply impl/reversibility args))

(defn run "Delegates to `kimun.declare.generate/run`; see the component interface." [& args] (apply impl/run args))

(defn select-recipes "Delegates to `kimun.declare.generate/select-recipes`; see the component interface." [& args] (apply impl/select-recipes args))

(defn writeback-plan "Delegates to `kimun.declare.generate/writeback-plan`; see the component interface." [& args] (apply impl/writeback-plan args))
