(ns legos.registry.interface
  "Public interface of the `registry` component."
  (:require [legos.registry.core :as core]))

(defn make-registry
  "Builds the default piece registry over a Kimun `world` (see `legos.world.interface/open-world`) and an `llm-fn`, choosing the decide driver by `:protocol` (`:prompt` or `:sexpr`)."
  [opts]
  (core/make-registry opts))

(defn open-registry
  "Like `make-registry` but returns the atom holding the registry (the one pieces see as `:registry`, with `:reload-registry!` in their ctx): what turns pass to `run-agent` so a lego defined in the turn is a tool in the same turn."
  [opts]
  (core/open-registry opts))

(defn current
  "The registry map of `r`, a map or the atom of `open-registry`."
  [r]
  (core/current r))
