(ns kimun.links.interface.recovery
  "Public interface of the `links` component sub-namespace `recovery`: delegating wrappers over `kimun.links.recovery` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.links.recovery :as impl]))

(defn stem "Delegates to `kimun.links.recovery/stem`; see the component interface." [& args] (apply impl/stem args))
