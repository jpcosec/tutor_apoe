(ns legos.kit.core-test
  "Utilidades compartidas: lectura de entradas y envoltorio de herramientas."
  (:require [clojure.test :refer [deftest is]]
            [legos.kit.interface :as kit]))

(deftest inputs-are-read-by-string-or-keyword
  (is (= "a" (kit/getk {"x" "a"} "x")))
  (is (= "a" (kit/getk {:x "a"} "x")))
  (is (= 5 (kit/num-input {"n" "5"} "n" 1)))
  (is (= 1 (kit/num-input {} "n" 1))))

(deftest tool-piece-wraps-a-function
  (let [p (kit/tool-piece "piece.t" "t.cap" (fn [i] {"v" (get i "a")}) {:inputs [{:name "a" :type "string"}]})]
    (is (= #{"t.cap"} (:promises p)))
    (is (= {"v" 1} ((:execute p) {} {"a" 1})))))
