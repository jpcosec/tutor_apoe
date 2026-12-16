(ns legos.jev.interface
  "Public interface of the `jev` component."
  (:require [legos.jev.core :as core]))

(defn default-jev
  "The default Jev gate `{:policy :jev-fn}` when a TypeSafe key is configured (`:api-key` option or the environment), or nil so callers run without Jev instead of failing."
  ([] (core/default-jev))
  ([opts] (core/default-jev opts)))

(defn gate
  "Runs `jev-fn` only when `policy` gates the action of `decision`, checks the result and returns the decision; a gated decision that fails Jev raises `:legos.jev/rejected` before anything mutates."
  ([policy decision jev-fn] (core/gate policy decision jev-fn))
  ([policy decision jev-fn ctx] (core/gate policy decision jev-fn ctx)))

(defn gated-action?
  "True when `policy` gates decision `action` (name membership in `:applies-to`)."
  [policy action]
  (core/gated-action? policy action))

(defn make-typesafe-jev-fn
  "Builds a `(fn [policy decision] JevResult)` over the TypeSafe SystemOne API (`POST /v1/systemone`, model `jev-latest` by default) that validates the answer against the policy and fails closed on any mismatch."
  ([] (core/make-typesafe-jev-fn))
  ([opts] (core/make-typesafe-jev-fn opts)))

(defn policy-for-agent
  "The declared Jev policy of `agent-id` by naming convention (`agent.zero.jev` -> `policy.agent-zero-jev`), or nil."
  [db agent-id]
  (core/policy-for-agent db agent-id))
