(ns legos.copy-text.interface
  "Frente del lego piece.copy-text: `execute` y nada mas publico."
  (:require [legos.copy-text.core :as core]))

(defn execute
  "Echoes the `text` input on the `value` port."
  [ctx inputs]
  (core/execute ctx inputs))
