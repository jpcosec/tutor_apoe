(ns legos.goal-verify.core-test
  "Completion test del lego goal-verify."
  (:require [clojure.test :refer [deftest is]]
            [legos.goal-verify.interface :as goal-verify]))

(deftest checks-criteria-and-tool-receipts
  (let [ctx {:query-fn (fn [term] (= "own" term))}
        goal {:criteria [{:name "answer" :path ["answer"] :operator :equals :expected 42}
                         {:name "known" :path ["ref"] :operator :knowledge_exists}]}]
    (is (:passed (goal-verify/execute ctx {:candidate {"answer" 42 "ref" "own"} :goal goal})))
    (let [r (goal-verify/execute ctx {:candidate {"answer" 41 "ref" "otro"} :goal goal})]
      (is (not (:passed r)))
      (is (= [false false] (mapv :passed (:reports r)))))
    (let [r (goal-verify/execute ctx {:candidate {} :events [] :goal {:required-tools ["piece.copy-text"]}})]
      (is (not (:passed r)))
      (is (= ["piece.copy-text"] (:missing (first (:reports r))))))))
