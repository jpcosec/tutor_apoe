(ns legos.turn.core-test
  "Parseo de argumentos de un turno de agente."
  (:require [clojure.test :refer [deftest is]]
            [legos.turn.core :as turn]))

(deftest turn-args-parsing
  (is (= {:provider :google :model "gemini-x" :agent-id "agent.zero.sexpr"
          :protocol :sexpr :goal-text "resuelve esto ahora"}
         (turn/parse-args ["--provider" "google" "--model" "gemini-x"
                           "--agent" "agent.zero.sexpr" "--protocol" "sexpr"
                           "resuelve" "esto" "ahora"]))))

(deftest effort-is-a-cli-option
  ;; live: Sonnet 5 at its default effort thought 10-15 min per decision in apos-reflect
  (is (= "medium" (:effort (turn/parse-args ["--model" "m" "--effort" "medium"])))))
