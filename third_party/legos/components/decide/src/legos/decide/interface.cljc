(ns legos.decide.interface
  "Frente del lego piece.decide: `execute` y nada mas publico."
  (:require [legos.decide.core :as core]))

(defn execute
  "Proposes one typed decision from the turn view by calling the ctx :driver."
  [ctx inputs]
  (core/execute ctx inputs))
