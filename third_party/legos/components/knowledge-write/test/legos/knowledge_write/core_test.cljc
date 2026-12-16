(ns legos.knowledge-write.core-test
  "Completion test del lego knowledge-write."
  (:require [clojure.test :refer [deftest is]]
            [legos.knowledge-write.interface :as knowledge-write]))

(deftest rejects-a-malformed-target
  (is (= :legos.knowledge/bad-write-target
         (try (knowledge-write/execute {} {:target "own"})
              (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
                (:type (ex-data e)))))))
