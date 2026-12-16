(ns kimun.declare.interface.reading
  "Public interface of the `declare` component sub-namespace `reading`: delegating wrappers over `kimun.declare.reading` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.declare.reading :as impl]))

(defn combine "Delegates to `kimun.declare.reading/combine`; see the component interface." [& args] (apply impl/combine args))

(def doc-of "Delegates to `kimun.declare.reading/doc-of`; see the component interface." impl/doc-of)

(defn run "Delegates to `kimun.declare.reading/run`; see the component interface." [& args] (apply impl/run args))
