(ns legos.fork.interface
  "Frente del lego piece.fork: `execute` y nada mas publico."
  (:require [legos.fork.core :as core]))

(defn execute
  "Delegates a sub-goal to a child turn and returns only its compressed summary."
  [ctx inputs]
  (core/execute ctx inputs))
