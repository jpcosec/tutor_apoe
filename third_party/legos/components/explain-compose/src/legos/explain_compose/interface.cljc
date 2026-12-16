(ns legos.explain-compose.interface
  "Frente del lego piece.explain-compose: `execute` y nada mas publico."
  (:require [legos.explain-compose.core :as core]))

(defn execute
  "Joins the texts of the cited sources and lists exactly their references, in citation order."
  [ctx inputs]
  (core/execute ctx inputs))
