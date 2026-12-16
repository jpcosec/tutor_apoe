(ns kimun.ops.interface.envelope
  "Public interface of the `ops` component sub-namespace `envelope`: delegating wrappers over `kimun.ops.envelope` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ops.envelope :as impl]))

(defn exit-code "Delegates to `kimun.ops.envelope/exit-code`; see the component interface." [& args] (apply impl/exit-code args))

(defn failure "Delegates to `kimun.ops.envelope/failure`; see the component interface." [& args] (apply impl/failure args))

(defn ok "Delegates to `kimun.ops.envelope/ok`; see the component interface." [& args] (apply impl/ok args))

(defn type-name "Delegates to `kimun.ops.envelope/type-name`; see the component interface." [& args] (apply impl/type-name args))
