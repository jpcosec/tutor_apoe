(ns legos.copy-text.core-test
  "Completion test del lego copy-text."
  (:require [clojure.test :refer [deftest is]]
            [legos.copy-text.interface :as copy-text]))

(deftest echoes-text
  (is (= {"value" "hola"} (copy-text/execute {} {"text" "hola"})))
  (is (= {"value" "hola"} (copy-text/execute {} {:text "hola"}))))
