(ns kimun.rdf.interface.turtle
  "Public interface of the `rdf` component sub-namespace `turtle`: delegating wrappers over `kimun.rdf.turtle` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.rdf.turtle :as impl]))

(defn compile-db "Delegates to `kimun.rdf.turtle/compile-db`; see the component interface." [& args] (apply impl/compile-db args))

(defn compile-nquads "Delegates to `kimun.rdf.turtle/compile-nquads`; see the component interface." [& args] (apply impl/compile-nquads args))

(defn nt-term "Delegates to `kimun.rdf.turtle/nt-term`; see the component interface." [& args] (apply impl/nt-term args))

(defn resolved-anchors "Delegates to `kimun.rdf.turtle/resolved-anchors`; see the component interface." [& args] (apply impl/resolved-anchors args))
