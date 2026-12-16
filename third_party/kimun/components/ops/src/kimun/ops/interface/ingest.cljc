(ns kimun.ops.interface.ingest
  "Public interface of the `ops` component sub-namespace `ingest`: delegating wrappers over `kimun.ops.ingest` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ops.ingest :as impl]))

(defn ingest "Delegates to `kimun.ops.ingest/ingest`; see the component interface." [& args] (apply impl/ingest args))
