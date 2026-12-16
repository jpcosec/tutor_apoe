(ns kimun.ports.interface.exec
  "Public interface of the `ports` component sub-namespace `exec`: delegating wrappers over `kimun.ports.exec` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ports.exec :as impl]))

(def Executor "Delegates to `kimun.ports.exec/Executor`; see the component interface." impl/Executor)

(defn execute "Delegates to `kimun.ports.exec/execute`; see the component interface." [& args] (apply impl/execute args))
