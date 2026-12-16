(ns kimun.ops.interface.pod
  "Public interface of the `ops` component sub-namespace `pod`: delegating wrappers over `kimun.ops.pod` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ops.pod :as impl]))

(defn install-pod! "Delegates to `kimun.ops.pod/install-pod!`; see the component interface." [& args] (apply impl/install-pod! args))

(defn resolved-pod "Delegates to `kimun.ops.pod/resolved-pod`; see the component interface." [& args] (apply impl/resolved-pod args))
