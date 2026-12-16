(ns kimun.models.interface.subgraph
  "Public interface of the `models` component sub-namespace `subgraph`: delegating wrappers over `kimun.models.subgraph` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.models.subgraph :as impl]))

(defn ancestors-of "Delegates to `kimun.models.subgraph/ancestors-of`; see the component interface." [& args] (apply impl/ancestors-of args))

(defn compose-projections "Delegates to `kimun.models.subgraph/compose-projections`; see the component interface." [& args] (apply impl/compose-projections args))

(defn compose-selector "Delegates to `kimun.models.subgraph/compose-selector`; see the component interface." [& args] (apply impl/compose-selector args))

(defn hierarchy "Delegates to `kimun.models.subgraph/hierarchy`; see the component interface." [& args] (apply impl/hierarchy args))

(defn index-models "Delegates to `kimun.models.subgraph/index-models`; see the component interface." [& args] (apply impl/index-models args))

(defn isa-model? "Delegates to `kimun.models.subgraph/isa-model?`; see the component interface." [& args] (apply impl/isa-model? args))
