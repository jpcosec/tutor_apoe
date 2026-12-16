(ns kimun.errors.interface.errors
  "Public interface of the `errors` component sub-namespace `errors`: delegating wrappers over `kimun.errors.errors` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.errors.errors :as impl]))

(defn exit-for "Delegates to `kimun.errors.errors/exit-for`; see the component interface." [& args] (apply impl/exit-for args))

(defn wrap "Delegates to `kimun.errors.errors/wrap`; see the component interface." [& args] (apply impl/wrap args))
