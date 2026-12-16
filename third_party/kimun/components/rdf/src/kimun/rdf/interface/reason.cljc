(ns kimun.rdf.interface.reason
  "Public interface of the `rdf` component sub-namespace `reason`: delegating wrappers over `kimun.rdf.reason` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.rdf.reason :as impl]))

(def grammar-prefixes "Delegates to `kimun.rdf.reason/grammar-prefixes`; see the component interface." impl/grammar-prefixes)

(defn reason-ops "Delegates to `kimun.rdf.reason/reason-ops`; see the component interface." [& args] (apply impl/reason-ops args))
