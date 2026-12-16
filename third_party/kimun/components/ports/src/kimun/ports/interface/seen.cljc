(ns kimun.ports.interface.seen
  "Public interface of the `ports` component sub-namespace `seen`: delegating wrappers over `kimun.ports.seen` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ports.seen :as impl]))

(defn raw "Delegates to `kimun.ports.seen/raw`; see the component interface." [& args] (apply impl/raw args))

(defn read-pointer "Delegates to `kimun.ports.seen/read-pointer`; see the component interface." [& args] (apply impl/read-pointer args))

(defn write-pointer! "Delegates to `kimun.ports.seen/write-pointer!`; see the component interface." [& args] (apply impl/write-pointer! args))
