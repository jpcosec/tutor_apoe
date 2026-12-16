(ns kimun.models.interface.descriptor
  "Public interface of the `models` component sub-namespace `descriptor`: delegating wrappers over `kimun.models.descriptor` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.models.descriptor :as impl]))

(defn validate! "Delegates to `kimun.models.descriptor/validate!`; see the component interface." [& args] (apply impl/validate! args))
