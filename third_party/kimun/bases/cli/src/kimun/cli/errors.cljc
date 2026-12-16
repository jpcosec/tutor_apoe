(ns kimun.cli.errors
  "Error contract of the `kimun` CLI (docs/v2/06 §1): thin facade over
   `kimun.face.errors` mapping every kernel or surface error `:type` to a
   process exit code and turning any Throwable that escapes a command into a
   failure envelope, never a stacktrace."
  (:require [kimun.errors.interface.errors :as surface-errors]))

(defn exit-for
  "Exit code for error `type` (a namespaced keyword) with optional `data`
   (`kimun.face.errors/exit-for`)."
  ([type] (surface-errors/exit-for type))
  ([type data] (surface-errors/exit-for type data)))

(defn wrap
  "Runs `thunk` and returns an envelope, turning any escaped Throwable into a
   failure envelope (`kimun.face.errors/wrap`)."
  [thunk]
  (surface-errors/wrap thunk))
