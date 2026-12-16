(ns kimun.graph.interface.types
  "Public interface of the `graph` component sub-namespace `types`: delegating wrappers over `kimun.graph.types` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.graph.types :as impl]))


(defn node-kind "Delegates to `kimun.graph.types/node-kind`; see the component interface." [& args] (apply impl/node-kind args))

(def relation-kinds "Delegates to `kimun.graph.types/relation-kinds`; see the component interface." impl/relation-kinds)

(defn valid-command-def? "Delegates to `kimun.graph.types/valid-command-def?`; see the component interface." [& args] (apply impl/valid-command-def? args))

(defn valid-plugin-def? "Delegates to `kimun.graph.types/valid-plugin-def?`; see the component interface." [& args] (apply impl/valid-plugin-def? args))

(defn valid-type-def? "Delegates to `kimun.graph.types/valid-type-def?`; see the component interface." [& args] (apply impl/valid-type-def? args))
