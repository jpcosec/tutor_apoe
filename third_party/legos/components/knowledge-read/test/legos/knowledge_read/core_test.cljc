(ns legos.knowledge-read.core-test
  "Completion test del lego knowledge-read, sobre el mundo vivo del proyecto."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [legos.knowledge-read.interface :as knowledge-read]
            [legos.world.interface :as world]))

(def ^:dynamic *world* nil)

(use-fixtures :once (fn [f] (binding [*world* (world/open-world ".")]
                              (try (f) (finally (world/close-world *world*))))))

(deftest reads-propositions-about-a-term
  (let [r (knowledge-read/execute {:world *world*} {:target "agent.zero"})]
    (is (= "unico" (:outcome r)))
    (is (some #(= "legos.onto/uses" (:r %)) (:documents r))))
  (is (= "missing" (:outcome (knowledge-read/execute {:world *world*} {:target "no.existe.jamas"})))))
