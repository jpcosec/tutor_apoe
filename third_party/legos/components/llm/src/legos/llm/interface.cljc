(ns legos.llm.interface
  "Public interface of the `llm` component."
  (:require [legos.llm.core :as core]))

(defn llm-fn-for
  "Builds the `llm-fn` for `provider` (`:openrouter` / `:google` / `:anthropic`) and `model`."
  [provider model & more]
  (apply core/llm-fn-for provider model more))

(defn make-http-transport
  "Builds the default HTTP transport, which retries transient statuses (429/5xx) with exponential backoff and bounds each attempt with timeouts so a hung provider cannot hang a turn."
  [opts]
  (core/make-http-transport opts))

(defn with-usage-sink
  "Calls `f` with the usage sink atom bound; llm calls record into it."
  [sink f]
  (binding [core/*usage-sink* sink] (f)))

(defn usage-sink
  "Currently bound usage sink atom, or nil."
  []
  core/*usage-sink*)
