(ns legos.fs-edit.interface
  "Frente del lego piece.fs-edit: `execute` y nada mas publico."
  (:require [legos.fs-edit.core :as core]))

(defn execute
  "Applies exact replacements to a file, leaving a reversible effect."
  [ctx inputs]
  (core/execute ctx inputs))
