(ns kimun.declare.interface.amend
  "Public interface of the `declare` component sub-namespace `amend`: delegating wrappers over `kimun.declare.amend` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.declare.amend :as impl]))

(defn redirect-form "Delegates to `kimun.declare.amend/redirect-form`; see the component interface." [& args] (apply impl/redirect-form args))

(defn rename-form "Delegates to `kimun.declare.amend/rename-form`; see the component interface." [& args] (apply impl/rename-form args))

(defn retype-form "Delegates to `kimun.declare.amend/retype-form`; see the component interface." [& args] (apply impl/retype-form args))
