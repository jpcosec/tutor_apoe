(ns legos.goal-verify.interface
  "Frente del lego piece.goal-verify: `execute` y nada mas publico."
  (:require [legos.goal-verify.core :as core]))

(defn execute
  "Evaluates the criteria of `goal` against `candidate`; ctx :query-fn (default: the world graph) resolves reference terms."
  [ctx inputs]
  (core/execute ctx inputs))
