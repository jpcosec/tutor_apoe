(ns kimun.links.interface.core
  "Public interface of the `links` component sub-namespace `core`: delegating wrappers over `kimun.links.core` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.links.core :as impl]))

(defn recover-links "Delegates to `kimun.links.core/recover-links`; see the component interface." [& args] (apply impl/recover-links args))
