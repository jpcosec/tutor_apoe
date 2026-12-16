(ns legos.providers.interface
  "Public interface of the `providers` component."
  (:require [legos.providers.core :as core]))

(defn context-window
  "Catalog context window for provider+model; `default` when unknown."
  [provider model & more]
  (apply core/context-window provider model more))

(defn estimate-cost
  "USD estimate for `usage` {:input n :output n} of provider+model from catalog prices; nil when the model is not catalogued."
  [provider model opts2]
  (core/estimate-cost provider model opts2))

(defn llm-fn-for-model
  "The provider-service entry point: turns a model id (and optional `:provider`, `:transport`, `:on-delta`) into an `llm-fn` with credentials resolved from the environment or auth storage."
  [model & more]
  (apply core/llm-fn-for-model model more))
