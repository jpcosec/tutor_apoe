(ns legos.contracts.interface
  "Public interface of the `contracts` component."
  (:require [legos.contracts.core :as core]))

(defn validate-decision
  "Validates one Decision map `{:action :target :inputs :bindings :outputs}` against the closed per-action contract."
  [opts]
  (core/validate-decision opts))
