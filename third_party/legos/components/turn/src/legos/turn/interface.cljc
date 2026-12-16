(ns legos.turn.interface
  "Public interface of the `turn` component."
  (:require [legos.turn.core :as core]))

(defn parse-args
  "Parses `[--provider P --model M --agent ID] goal text...` into an opts map."
  [args]
  (core/parse-args args))

(defn run-turn
  "Runs one agent turn from parsed opts and returns the loop result."
  [opts]
  (core/run-turn opts))
