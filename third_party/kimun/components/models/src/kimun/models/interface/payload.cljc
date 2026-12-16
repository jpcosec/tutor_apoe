(ns kimun.models.interface.payload
  "Public interface of the `models` component sub-namespace `payload`: delegating wrappers over `kimun.models.payload` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.models.payload :as impl]))

(defn read-file "Delegates to `kimun.models.payload/read-file`; see the component interface." [& args] (apply impl/read-file args))
