(ns kimun.ports.interface.default
  "Public interface of the `ports` component sub-namespace `default`: delegating wrappers over `kimun.ports.default` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ports.default :as impl]))

(def host "Delegates to `kimun.ports.default/host`; see the component interface." impl/host)
