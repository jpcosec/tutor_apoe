(ns legos.output.interface
  "Public interface of the `output` component."
  (:require [legos.output.core :as core]))

(def budget
  "The single output budget of every reading piece: 2000 lines, 50 000 bytes, 500 chars per line."
  core/budget)

(defn truncate-line
  "Cuts `s` to `max-chars` (default 500), marking how much was dropped."
  ([s] (core/truncate-line s))
  ([s max-chars] (core/truncate-line s max-chars)))

(defn truncate-head
  "Keeps the head of `text` within the budget; returns `{:text :truncated? :shown :total-lines :total-bytes}`."
  ([text] (core/truncate-head text))
  ([text opts] (core/truncate-head text opts)))

(defn overflow!
  "Applies the budget to `text`; beyond it saves the full text under `runs/agent-dev/out` and returns the head plus `:truncated` with the suggested next call and the full path."
  [text opts]
  (core/overflow! text opts))
