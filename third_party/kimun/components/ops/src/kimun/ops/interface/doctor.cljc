(ns kimun.ops.interface.doctor
  "Public interface of the `ops` component sub-namespace `doctor`: delegating wrappers over `kimun.ops.doctor` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ops.doctor :as impl]))

(defn diagnose "Delegates to `kimun.ops.doctor/diagnose`; see the component interface." [& args] (apply impl/diagnose args))
