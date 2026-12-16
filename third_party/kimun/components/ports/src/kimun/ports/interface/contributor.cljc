(ns kimun.ports.interface.contributor
  "Public interface of the `ports` component sub-namespace `contributor`: delegating wrappers over `kimun.ports.contributor` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ports.contributor :as impl]))

(def Contributor "Delegates to `kimun.ports.contributor/Contributor`; see the component interface." impl/Contributor)

(defn check-request "Delegates to `kimun.ports.contributor/check-request`; see the component interface." [& args] (apply impl/check-request args))

(defn contribute "Delegates to `kimun.ports.contributor/contribute`; see the component interface." [& args] (apply impl/contribute args))
