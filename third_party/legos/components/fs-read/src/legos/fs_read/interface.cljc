(ns legos.fs-read.interface
  "Frente del lego piece.fs-read: `execute` y nada mas publico."
  (:require [legos.fs-read.core :as core]))

(defn execute
  "Reads a file as numbered lines with its hash, paginated under the output budget."
  [ctx inputs]
  (core/execute ctx inputs))
