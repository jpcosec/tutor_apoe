(ns kimun.rdf.interface.process
  "Public interface of the `rdf` component sub-namespace `process`: delegating wrappers over `kimun.rdf.process` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.rdf.process :as impl]))

(defn engine "Delegates to `kimun.rdf.process/engine`; see the component interface." [& args] (apply impl/engine args))

(defn python-path "Delegates to `kimun.rdf.process/python-path`; see the component interface." [& args] (apply impl/python-path args))
