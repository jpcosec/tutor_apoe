(ns legos.contracts.core-test
  "Especificacion ejecutable del vocabulario cerrado de acciones y de la
   forma de cada Decision."
  (:require [clojure.test :refer [deftest is testing]]
            [legos.contracts.core :as contracts]))

(defn- invalid-type [f]
  (try (f) nil
       (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
         (:type (ex-data e)))))

(deftest closed-vocabulary
  (is (= ["read" "write" "act" "verify"] contracts/decision-actions))
  (testing "an unknown action is invalid, synonyms included"
    (is (= :legos.decision/invalid
           (invalid-type #(contracts/validate-decision {:action "inspect" :target "own"}))))))

(deftest per-action-shape
  (testing "read/write accept only a target"
    (is (contracts/validate-decision {:action "read" :target "own"}))
    (is (= :legos.decision/invalid
           (invalid-type #(contracts/validate-decision {:action "read" :target "own" :inputs {:x 1}}))))
    (is (= :legos.decision/invalid
           (invalid-type #(contracts/validate-decision {:action "write" :outputs {:x 1}})))))
  (testing "act takes a target plus literal inputs xor bindings"
    (is (contracts/validate-decision {:action "act" :target "copy.text" :inputs {:text "hola"}}))
    (is (contracts/validate-decision {:action "act" :target "copy.text"
                                      :bindings {:text {:step 1 :port "value"}}}))
    (is (= :legos.decision/invalid
           (invalid-type #(contracts/validate-decision
                           {:action "act" :target "copy.text"
                            :inputs {:text "hola"}
                            :bindings {:text {:step 1 :port "value"}}})))))
  (testing "verify accepts only outputs"
    (is (contracts/validate-decision {:action "verify" :outputs {:value {:answer 42}}}))
    (is (= :legos.decision/invalid
           (invalid-type #(contracts/validate-decision
                           {:action "verify" :target "x" :outputs {}}))))))
