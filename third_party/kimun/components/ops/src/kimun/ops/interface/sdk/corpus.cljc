(ns kimun.ops.interface.sdk.corpus
  "Public interface of the `ops` component sub-namespace `sdk.corpus`: delegating wrappers over `kimun.ops.sdk.corpus` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ops.sdk.corpus :as impl]))

(defn lint-links-project "Delegates to `kimun.ops.sdk.corpus/lint-links-project`; see the component interface." [& args] (apply impl/lint-links-project args))
