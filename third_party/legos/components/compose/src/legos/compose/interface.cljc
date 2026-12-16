(ns legos.compose.interface
  "Public interface of the `compose` component: pieces composed of pieces."
  (:require [legos.compose.core :as core]))

(defn resolve-bindings
  "Merges literal `inputs` with `bindings` (`{port {:step s :port p}}`) resolved against the outputs of earlier steps."
  [inputs bindings outputs-by-step]
  (core/resolve-bindings inputs bindings outputs-by-step))

(defn port-compatible?
  "True when an output of type `out-type` can feed an input of type `in-type`: structural and recursive, with no implicit wildcard (see `type-problem`)."
  [out-type in-type]
  (core/port-compatible? out-type in-type))

(defn validate-composition
  "Checks a composition's ports and types before it is declared (and its cycles); raises `:legos.compose/port-mismatch`, `:legos.compose/unknown-piece` or `:legos.compose/cycle`."
  [id spec contracts composition-of]
  (core/validate-composition id spec contracts composition-of))

(defn run-composition
  "Runs a composition's steps in order over a registry and returns the declared outputs."
  [spec registry ctx inputs via-id]
  (core/run-composition spec registry ctx inputs via-id))

(defn type-problem
  "Nil when `out` can feed `in`; else the reason (missing required field, wrong item type...)."
  [out in]
  (core/type-problem out in))

(defn type-shape
  "The structure of a type as plain data: a primitive name, `[items]` for a list, `{field type}` for a record (`name?` marks an optional field)."
  [t]
  (core/type-shape t))

(defn check-inputs!
  "Validates the inputs of a piece against its declared input types before it runs; raises `:legos.contract/input-mismatch` naming the missing field or the type that does not fit."
  [piece-id ports inputs]
  (core/check-inputs! piece-id ports inputs))

(defn type-label
  "A short printable name of a type: the primitive, or the name the type was declared with."
  [t]
  (core/type-label t))
