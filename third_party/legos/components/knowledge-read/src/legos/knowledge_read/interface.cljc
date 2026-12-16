(ns legos.knowledge-read.interface
  "Frente del lego piece.knowledge-read: `execute` y nada mas publico."
  (:require [legos.knowledge-read.core :as core]))

(defn execute
  "Reads a target term from the live graph of ctx :world and returns every proposition touching it."
  [ctx inputs]
  (core/execute ctx inputs))
