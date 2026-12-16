(ns kimun.graph.interface.odrl
  "Public interface of the `graph` component sub-namespace `odrl`: delegating
   wrappers over `kimun.graph.odrl` for the vars used outside the component."
  (:require [kimun.graph.odrl :as impl]))

(defn decision "Delegates to `kimun.graph.odrl/decision`; see the component interface." [& args] (apply impl/decision args))

(defn keyword-policy "Delegates to `kimun.graph.odrl/keyword-policy`; see the component interface." [& args] (apply impl/keyword-policy args))
