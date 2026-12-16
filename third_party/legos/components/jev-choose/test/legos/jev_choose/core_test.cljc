(ns legos.jev-choose.core-test
  "Completion test del lego jev-choose."
  (:require [clojure.test :refer [deftest is]]
            [legos.jev-choose.interface :as jev-choose]))

(deftest chooses-with-the-ctx-jev-fn
  (is (= {:accepted true :policy :p :decision :d}
         (jev-choose/execute {:jev-fn (fn [policy decision] {:accepted true :policy policy :decision decision})}
                             {:policy :p :decision :d}))))
