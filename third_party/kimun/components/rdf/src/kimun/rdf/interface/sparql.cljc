(ns kimun.rdf.interface.sparql
  "Public interface of the `rdf` component sub-namespace `sparql`: delegating wrappers over `kimun.rdf.sparql` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.rdf.sparql :as impl]))

(defn query "Delegates to `kimun.rdf.sparql/query`; see the component interface." [& args] (apply impl/query args))
