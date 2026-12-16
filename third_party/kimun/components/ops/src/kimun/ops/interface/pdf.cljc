(ns kimun.ops.interface.pdf
  "Public interface of the `ops` component sub-namespace `pdf`: delegating
   wrappers over `kimun.ops.pdf` for the vars used outside the component."
  (:require [kimun.ops.pdf :as impl]))

(defn blocks "Delegates to `kimun.ops.pdf/blocks`; see the component interface." [& args] (apply impl/blocks args))

(defn ingest! "Delegates to `kimun.ops.pdf/ingest!`; see the component interface." [& args] (apply impl/ingest! args))
