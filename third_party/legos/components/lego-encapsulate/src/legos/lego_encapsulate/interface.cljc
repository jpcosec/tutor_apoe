(ns legos.lego-encapsulate.interface
  "Frente del lego piece.lego-encapsulate: `execute`, `run-cases` (su completion
   test cases:<id> para los legos compuestos) y el contraste puro."
  (:require [legos.lego-encapsulate.contrast :as contrast]
            [legos.lego-encapsulate.core :as core]))

(defn execute
  "Encapsulates a process the agent reflected on: contrasts the reflection with its evidence, tests it with a prediction declared before running, and only then writes the lego folder."
  [ctx inputs]
  (core/execute ctx inputs))

(defn run-cases
  "Runs the cases of composed lego `piece-id` against the live registry of `ctx`: `{:ok :results}`."
  [ctx piece-id]
  (core/run-cases ctx piece-id))

(defn contrast
  "Pure: contrasts `abstraction` with `runs` (`[{:record :run}]`); `{:findings :checks :cases}`."
  [abstraction runs]
  (contrast/contrast abstraction runs))
