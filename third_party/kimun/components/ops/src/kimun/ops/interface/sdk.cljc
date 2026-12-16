(ns kimun.ops.interface.sdk
  "Public interface of the `ops` component sub-namespace `sdk`: delegating wrappers over `kimun.ops.sdk` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ops.sdk :as impl]))

(defn make-sdk-fns "Delegates to `kimun.ops.sdk/make-sdk-fns`; see the component interface." [& args] (apply impl/make-sdk-fns args))
