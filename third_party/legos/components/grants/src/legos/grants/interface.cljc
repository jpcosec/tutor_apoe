(ns legos.grants.interface
  "Public interface of the `grants` component."
  (:require [legos.grants.core :as core]))

(defn authorize!
  "Checks `target` for `kind` (:read/:write) against the agent's declared scopes and, when non-nil, the caller's grants."
  [kind agent-scopes caller-scopes target]
  (core/authorize! kind agent-scopes caller-scopes target))
