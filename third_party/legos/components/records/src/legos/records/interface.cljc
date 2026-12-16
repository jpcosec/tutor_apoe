(ns legos.records.interface
  "Public interface of the `records` component."
  (:require [legos.records.core :as core]))

(defn list-records
  "Summaries of every record file in `dir`, sorted by execution id: `{:execution-id :status :agent}` (unreadable files report `:error`)."
  [dir]
  (core/list-records dir))

(defn load-record
  "The record stored under `dir` for `id`, or nil when absent/unreadable."
  [dir id]
  (core/load-record dir id))

(defn new-execution-id
  "A fresh execution id: `run-<uuid8>-<millis>`."
  []
  (core/new-execution-id))

(defn save-record!
  "Writes `record` (a map with `:execution-id`) as EDN to `<dir>/<execution-id>.edn`, creating `dir` when needed."
  [dir record]
  (core/save-record! dir record))

(defn save-turn-record!
  "Persists one finished agent turn: `{:execution-id :agent :goal :status :result :fallback :events}` as EDN under `dir`."
  [dir agent-id goal opts3]
  (core/save-turn-record! dir agent-id goal opts3))
