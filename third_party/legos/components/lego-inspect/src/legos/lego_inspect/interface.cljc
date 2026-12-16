(ns legos.lego-inspect.interface
  "Frente del lego piece.lego-inspect: `execute` y nada mas publico."
  (:require [legos.lego-inspect.core :as core]))

(defn execute
  "Unfolds a lego: its declaration and, when composed, its steps with the why of each and its reflection."
  [ctx inputs]
  (core/execute ctx inputs))
