(ns legos.loop.interface
  "Public interface of the `loop` component."
  (:require [legos.loop.core :as core]))

(defn run-agent
  "Runs one agent turn."
  [opts]
  (core/run-agent opts))
