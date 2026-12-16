(ns kimun.rdf.interface.shapes
  "Public interface of the `rdf` component sub-namespace `shapes`: delegating wrappers over `kimun.rdf.shapes` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.rdf.shapes :as impl]))

(defn shapes-graph "Delegates to `kimun.rdf.shapes/shapes-graph`; see the component interface." [& args] (apply impl/shapes-graph args))

(defn validate-shapes "Delegates to `kimun.rdf.shapes/validate-shapes`; see the component interface." [& args] (apply impl/validate-shapes args))
