(ns legos.fs-write.interface
  "Frente del lego piece.fs-write: `execute` y nada mas publico."
  (:require [legos.fs-write.core :as core]))

(defn execute
  "Creates or replaces a file, leaving a reversible effect."
  [ctx inputs]
  (core/execute ctx inputs))
