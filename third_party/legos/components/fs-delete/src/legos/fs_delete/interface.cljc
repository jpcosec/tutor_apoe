(ns legos.fs-delete.interface
  "Frente del lego piece.fs-delete: `execute` y nada mas publico."
  (:require [legos.fs-delete.core :as core]))

(defn execute
  "Removes a file, leaving a reversible effect."
  [ctx inputs]
  (core/execute ctx inputs))
