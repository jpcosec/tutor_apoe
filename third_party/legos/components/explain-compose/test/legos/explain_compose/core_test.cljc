(ns legos.explain-compose.core-test
  "Completion test del lego explain-compose."
  (:require [clojure.test :refer [deftest is]]
            [legos.explain-compose.interface :as explain-compose]))

(deftest joins-texts-and-cites-in-order
  (let [r (explain-compose/execute {} {"sources" {:quotes [{:reference "a" :text "uno"}
                                                          {:reference "b" :text "dos"}]}})]
    (is (= "uno\n\ndos" (get-in r ["explanation" "text"])))
    (is (= ["a" "b"] (get-in r ["explanation" "cites"])))))
