(ns kimun.rdf.interface.overlaps
  "Public interface of the `rdf` component sub-namespace `overlaps`: delegating wrappers over `kimun.rdf.overlaps` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.rdf.overlaps :as impl]))

(defn compute-overlaps "Delegates to `kimun.rdf.overlaps/compute-overlaps`; see the component interface." [& args] (apply impl/compute-overlaps args))
