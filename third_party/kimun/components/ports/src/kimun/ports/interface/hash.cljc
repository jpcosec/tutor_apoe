(ns kimun.ports.interface.hash
  "Public interface of the `ports` component sub-namespace `hash`: delegating wrappers over `kimun.ports.hash` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ports.hash :as impl]))

(defn sha256-hex "Delegates to `kimun.ports.hash/sha256-hex`; see the component interface." [& args] (apply impl/sha256-hex args))
