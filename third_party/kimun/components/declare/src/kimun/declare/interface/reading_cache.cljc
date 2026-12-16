(ns kimun.declare.interface.reading-cache
  "Public interface of the `declare` component sub-namespace `reading-cache`: delegating wrappers over `kimun.declare.reading-cache` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.declare.reading-cache :as impl]))

(defn open-cache "Delegates to `kimun.declare.reading-cache/open-cache`; see the component interface." [& args] (apply impl/open-cache args))
