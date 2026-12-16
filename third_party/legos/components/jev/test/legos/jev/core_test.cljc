(ns legos.jev.core-test
  "Jev como gate: solo interviene en las acciones declaradas, falla
   cerrado bajo umbral y nunca concede un target no declarado."
  (:require [clojure.test :refer [deftest is testing]]
            [legos.jev.core :as jev]))

(def policy {:id "policy.agent-zero-jev"
             :type :choice
             :applies-to ["write" "act"]
             :min-confidence 0.8
             :alternatives {"safe" "x" "none" "y"}})

(deftest ungated-actions-pass-through
  (is (= {:action "read" :target "own"}
         (jev/gate policy {:action "read" :target "own"}
                   (fn [_ _ & _ctx] (throw (ex-info "must not be called" {})))))))

(deftest gated-action-below-threshold-is-rejected
  (is (= :legos.jev/rejected
         (try (jev/gate policy {:action "write" :target "own"}
                        (fn [_ _ & _ctx] {:accepted true :certainty 0.4}))
              (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
                (:type (ex-data e)))))))

(deftest gated-action-above-threshold-proceeds
  (is (= {:action "act" :target "copy.text"}
         (jev/gate policy {:action "act" :target "copy.text"}
                   (fn [_ _ & _ctx] {:accepted true :certainty 0.95})))))

(deftest typesafe-driver-validates-choice-and-distribution
  (let [cells (atom [])
        ts-fn (jev/make-typesafe-jev-fn
               {:api-key "k"
                :transport (fn [req]
                             (swap! cells conj req)
                             {:status 200
                              :body (cheshire.core/generate-string
                                     {"model" "jev-latest"
                                      "answers" {"decision" {"type" "choice" "choice" "safe"
                                                             "confidence" 0.9
                                                             "probabilities" {"safe" 0.9 "none" 0.1}}}})})})
        result (ts-fn policy {:action "write"})]
    (is (true? (:accepted result)))
    (is (= "safe" (:choice result)))
    (let [payload (cheshire.core/parse-string (:body (first @cells)))]
      (is (= "jev-latest" (get payload "model")))
      (is (= {"safe" "x" "none" "y"} (get-in payload ["questions" "decision" "criteria"]))))))

(deftest typesafe-out-of-set-choice-is-not-accepted
  (let [ts-fn (jev/make-typesafe-jev-fn
               {:api-key "k"
                :transport (constantly {:status 200
                                        :body "{\"model\":\"jev-latest\",\"answers\":{\"decision\":{\"type\":\"choice\",\"choice\":\"invented\",\"confidence\":0.99,\"probabilities\":{\"invented\":1.0}}}}"})})]
    (is (false? (:accepted (ts-fn policy {:action "write"}))))))

(deftest policy-materializes-from-the-graph
  (let [db {:propositions [{:r "legos.onto/jev-question" :a {:term "policy.x"} :b "safe?"}
                           {:r "legos.onto/jev-min-confidence" :a {:term "policy.x"} :b "0.6"}
                           {:r "legos.onto/gates" :a {:term "policy.x"} :b "act"}
                           {:r "legos.onto/jev-option" :a {:term "policy.x"} :b {:term "option.authorized"}}
                           {:r "legos.onto/jev-option" :a {:term "policy.x"} :b {:term "option.none"}}
                           {:r "legos.onto/jev-option-target" :a {:term "option.authorized"} :b {:term "piece.copy-text"}}
                           {:r "legos.onto/jev-option-target" :a {:term "option.none"} :b {:term "piece.knowledge-read"}}]}
        policy (jev/policy-from-graph db "policy.x")]
    (is (= "safe?" (:question policy)))
    (is (= 0.6 (:min-confidence policy)))
    (is (= ["act"] (:applies-to policy)))
    (is (= {"authorized" "piece.copy-text" "none" "piece.knowledge-read"} (:alternatives policy)))
    (is (nil? (jev/policy-from-graph db "policy.absent")))))

(deftest default-policy-gates-act-and-write-only
  (is (= ["act" "write"] (:applies-to jev/default-policy)))
  (is (contains? (:alternatives jev/default-policy) "authorized"))
  (is (nil? (jev/default-jev {:api-key ""}))))

(deftest unaccepted-result-is-rejected-even-with-high-certainty
  (is (= :legos.jev/rejected
         (try (jev/check-result policy {:accepted false :certainty 0.99})
              (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
                (:type (ex-data e)))))))
