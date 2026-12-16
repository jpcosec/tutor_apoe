(ns legos.fs-grep.interface
  "Frente del lego piece.fs-grep: `execute` y nada mas publico."
  (:require [legos.fs-grep.core :as core]))

(defn execute
  "Searches file contents with ripgrep."
  [ctx inputs]
  (core/execute ctx inputs))
