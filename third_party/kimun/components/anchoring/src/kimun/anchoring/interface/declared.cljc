(ns kimun.anchoring.interface.declared
  "Public interface of the `anchoring` component sub-namespace `declared`: delegating wrappers over `kimun.anchoring.declared` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.anchoring.declared :as impl]))

(defn states "Delegates to `kimun.anchoring.declared/states`; see the component interface." [& args] (apply impl/states args))

(defn translate "Delegates to `kimun.anchoring.declared/translate`; see the component interface." [& args] (apply impl/translate args))
