(ns legos.knowledge-write.interface
  "Frente del lego piece.knowledge-write: `execute` y nada mas publico."
  (:require [legos.knowledge-write.core :as core]))

(defn execute
  "Asserts the proposition map {:r :a :b} of `target` as a declaration (Kimun `assert!`), leaving a reversible activity."
  [ctx inputs]
  (core/execute ctx inputs))
