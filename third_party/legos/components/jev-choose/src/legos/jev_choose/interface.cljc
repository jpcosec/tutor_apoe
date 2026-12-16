(ns legos.jev-choose.interface
  "Frente del lego piece.jev-choose: `execute` y nada mas publico."
  (:require [legos.jev-choose.core :as core]))

(defn execute
  "Runs the bounded Jev choice: ctx :jev-fn, else TypeSafe, else the LLM-bound driver."
  [ctx inputs]
  (core/execute ctx inputs))
