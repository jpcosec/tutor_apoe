(ns kimun.rdf.interface.engine
  "Public interface of the `rdf` component sub-namespace `engine`: delegating wrappers over `kimun.rdf.engine` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.rdf.engine :as impl]))

(defn close "Delegates to `kimun.rdf.engine/close`: stops the semantic engine (the Python adapter process); see the component interface." [& args] (apply impl/close args))

(defn health "Delegates to `kimun.rdf.engine/health`; see the component interface." [& args] (apply impl/health args))

(defn isomorphic "Delegates to `kimun.rdf.engine/isomorphic`; see the component interface." [& args] (apply impl/isomorphic args))

(defn sparql "Delegates to `kimun.rdf.engine/sparql`; see the component interface." [& args] (apply impl/sparql args))

(defn triples "Delegates to `kimun.rdf.engine/triples`; see the component interface." [& args] (apply impl/triples args))
