(ns legos.effect-undo.interface
  "Frente del lego piece.effect-undo: `execute` y nada mas publico."
  (:require [legos.effect-undo.core :as core]))

(defn execute
  "Reverts one effect or a whole execution."
  [ctx inputs]
  (core/execute ctx inputs))
