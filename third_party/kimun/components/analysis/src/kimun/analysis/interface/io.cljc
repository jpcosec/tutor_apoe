(ns kimun.analysis.interface.io
  "Public interface of the `analysis` component sub-namespace `io`: delegating wrappers over `kimun.analysis.io` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.analysis.io :as impl]))

(def projection-descriptor "Delegates to `kimun.analysis.io/projection-descriptor`; see the component interface." impl/projection-descriptor)

(defn to-node-link "Delegates to `kimun.analysis.io/to-node-link`; see the component interface." [& args] (apply impl/to-node-link args))
