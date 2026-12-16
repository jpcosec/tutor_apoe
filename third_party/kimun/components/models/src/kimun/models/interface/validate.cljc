(ns kimun.models.interface.validate
  "Public interface of the `models` component sub-namespace `validate`: delegating wrappers over `kimun.models.validate` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.models.validate :as impl]))

(defn validate "Delegates to `kimun.models.validate/validate`; see the component interface." [& args] (apply impl/validate args))
