(ns kimun.models.interface.edit
  "Public interface of the `models` component sub-namespace `edit`: delegating wrappers over `kimun.models.edit` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.models.edit :as impl]))

(defn rev-fields "Delegates to `kimun.models.edit/rev-fields`; see the component interface." [& args] (apply impl/rev-fields args))
