(ns kimun.analysis.interface.ast-compact
  "Public interface of the `analysis` component sub-namespace `ast-compact`: delegating wrappers over `kimun.analysis.ast-compact` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.analysis.ast-compact :as impl]))

(defn cluster-structures "Delegates to `kimun.analysis.ast-compact/cluster-structures`; see the component interface." [& args] (apply impl/cluster-structures args))

(defn compact-ast "Delegates to `kimun.analysis.ast-compact/compact-ast`; see the component interface." [& args] (apply impl/compact-ast args))

(defn infer-structure "Delegates to `kimun.analysis.ast-compact/infer-structure`; see the component interface." [& args] (apply impl/infer-structure args))
