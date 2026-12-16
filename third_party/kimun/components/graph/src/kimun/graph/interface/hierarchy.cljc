(ns kimun.graph.interface.hierarchy
  "Public interface of the `graph` component sub-namespace `hierarchy`: delegating wrappers over `kimun.graph.hierarchy` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.graph.hierarchy :as impl]))

(defn ancestors "Delegates to `kimun.graph.hierarchy/ancestors`; see the component interface." [& args] (apply impl/ancestors args))

(def calculated-by "Delegates to `kimun.graph.hierarchy/calculated-by`; see the component interface." impl/calculated-by)

(defn calculated-ops "Delegates to `kimun.graph.hierarchy/calculated-ops`; see the component interface." [& args] (apply impl/calculated-ops args))

(defn db-index "Delegates to `kimun.graph.hierarchy/db-index`; see the component interface." [& args] (apply impl/db-index args))

(defn descends? "Delegates to `kimun.graph.hierarchy/descends?`; see the component interface." [& args] (apply impl/descends? args))

(def empty-index "Delegates to `kimun.graph.hierarchy/empty-index`; see the component interface." impl/empty-index)

(defn index "Delegates to `kimun.graph.hierarchy/index`; see the component interface." [& args] (apply impl/index args))

(def subclass-relations "Delegates to `kimun.graph.hierarchy/subclass-relations`; see the component interface." impl/subclass-relations)
