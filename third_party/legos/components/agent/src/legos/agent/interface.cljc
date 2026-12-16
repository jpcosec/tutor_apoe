(ns legos.agent.interface
  "Public interface of the `agent` component."
  (:require [legos.agent.core :as core]))

(defn declared-scopes
  "The knowledge scopes an agent declares in the graph (`legos.onto/can-read` and `can-write`), returned as `{:read [...] :write [...]}` in declaration order."
  [db agent-id]
  (core/declared-scopes db agent-id))

(defn forks-of
  "The compressed summaries of the forks delegated by `parent-agent-id`, read back from graph propositions as `[{:fork-id :goal :result :status :trace}]`."
  [db parent-agent-id]
  (core/forks-of db parent-agent-id))

(defn materialize-agent
  "Binds agent `agent-id` in `db` to the pieces of `registry` through its declared `uses` propositions and returns its roles, callable pieces and connections."
  [db agent-id registry]
  (core/materialize-agent db agent-id registry))
