(ns legos.store.interface
  "Public interface of the `store` component."
  (:require [legos.store.core :as core]))

(defn catalog
  "Every registry node id, sorted (the `list_names` catalogue)."
  [registry]
  (core/catalog registry))

(defn catalog-describe
  "Describes one registry piece (`{:id :promises :inputs :outputs}`) or raises `:legos.store/unknown-node`."
  [registry id]
  (core/catalog-describe registry id))

(defn manifest-of
  "Derives a catalog manifest `{:id :version :kind :inputs :outputs}` from an executable piece map, keeping each port's name and declared type."
  [piece & more]
  (apply core/manifest-of piece more))

(defn run-composition
  "`pieces` maps instance name -> executable piece (`:execute (fn [ctx inputs] outputs)`)."
  [opts pieces inputs]
  (core/run-composition opts pieces inputs))

(defn validate-composition
  "Validates a composition definition (names, versions, port compatibility, single incoming edge, acyclicity) against the manifests `inspect-fn` returns, or raises `:legos.composition/*`."
  [opts inspect-fn]
  (core/validate-composition opts inspect-fn))
