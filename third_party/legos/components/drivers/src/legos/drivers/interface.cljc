(ns legos.drivers.interface
  "Public interface of the `drivers` component."
  (:require [legos.drivers.core :as core]))

(defn make-jev-driver
  "The bounded `jev.choose` driver over `llm-fn`: it asks one question with a closed answer and returns a JevResult for `legos.jev/check-result` to gate."
  ([llm-fn] (core/make-jev-driver llm-fn))
  ([llm-fn opts1] (core/make-jev-driver llm-fn opts1)))

(defn make-prompt-driver
  "The JSON `decide` driver over `llm-fn` (`(fn [prompt {:json-object true}] text)`), with one bounded retry on contract violations."
  ([llm-fn] (core/make-prompt-driver llm-fn))
  ([llm-fn opts1] (core/make-prompt-driver llm-fn opts1)))

(defn make-sexpr-driver
  "The strict sexpr `decide` driver over `llm-fn` (no JSON mode), one retry."
  ([llm-fn] (core/make-sexpr-driver llm-fn))
  ([llm-fn opts1] (core/make-sexpr-driver llm-fn opts1)))
