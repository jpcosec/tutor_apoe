(ns kimun.base.interface.merkle
  "Public interface of the `base` component sub-namespace `merkle`: delegating wrappers over `kimun.base.merkle` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.base.merkle :as impl]))

(defn build-tree "Delegates to `kimun.base.merkle/build-tree`; see the component interface." [& args] (apply impl/build-tree args))

(defn diff-trees "Delegates to `kimun.base.merkle/diff-trees`; see the component interface." [& args] (apply impl/diff-trees args))
