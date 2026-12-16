(ns legos.decide.core-test
  "Completion test del lego decide."
  (:require [clojure.test :refer [deftest is]]
            [legos.decide.interface :as decide]))

(deftest delegates-the-view-to-the-driver
  (is (= {:action "verify" :seen {:goal "x"}}
         (decide/execute {:driver (fn [view] {:action "verify" :seen view})} {:goal "x"}))))
