(ns legos.fs-list.interface
  "Frente del lego piece.fs-list: `execute` y nada mas publico."
  (:require [legos.fs-list.core :as core]))

(defn execute
  "Lists directory entries or glob matches."
  [ctx inputs]
  (core/execute ctx inputs))
