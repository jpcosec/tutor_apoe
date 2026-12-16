(ns legos.drivers.core-test
  "Drivers con modelo guionado: prompt-JSON con retry acotado, protocolo
   sexpr estricto, jev.choose acotado y la tool
   deterministica explain.compose."
  (:require [clojure.test :refer [deftest is testing]]
            [legos.drivers.core :as drivers]
            [legos.explain-compose.interface :as explain-compose]))

(defn- scripted-llm [replies]
  (let [q (atom (seq replies))
        calls (atom 0)]
    {:llm (fn [_prompt _opts]
            (swap! calls inc)
            (let [r (first @q)] (swap! q rest) r))
     :calls calls}))

(deftest prompt-driver-parses-fenced-json-and-drops-nulls
  (let [{:keys [llm]} (scripted-llm ["```json\n{\"action\":\"read\",\"target\":\"own\",\"thought\":null}\n```"])
        decide (drivers/make-prompt-driver llm)]
    (is (= {:action "read" :target "own"} (decide {:step 1})))))

(deftest prompt-driver-retries-once-on-bad-contract
  (let [{:keys [llm calls]} (scripted-llm ["{\"action\":\"nope\"}"
                                            "{\"action\":\"verify\",\"outputs\":{\"answer\":42}}"])
        decide (drivers/make-prompt-driver llm)
        decision (decide {:step 1})]
    (is (= "verify" (:action decision)))
    (is (= 2 @calls))))

(deftest prompt-driver-retries-when-action-is-missing
  (let [{:keys [llm calls]} (scripted-llm ["{\"thought\":\"sin accion\"}"
                                          "{\"action\":\"verify\",\"outputs\":{\"answer\":42}}"])
        decide (drivers/make-prompt-driver llm)]
    (is (= "verify" (:action (decide {:step 1}))))
    (is (= 2 @calls))))

(deftest sexpr-parser-port
  (testing "read with thought"
    (is (= {:action "read" :target "own" :thought "mirar"}
           (drivers/parse-decision-sexpr "(decision (action read) (target own) (thought \"mirar\"))"))))
  (testing "act with a literal input, a nested list value and a binding on another port"
    (is (= {:action "act" :target "copy.text"
            :inputs {"text" "hola"}
            :bindings {"items" {:step 1 :port "value"}}}
           (drivers/parse-decision-sexpr
            "(decision (action act) (target copy.text) (inputs (text \"hola\")) (bindings (items (ref 1 value))))"))))
  (testing "verify outputs become the candidate map, lists included"
    (is (= {:action "verify" :outputs {"answer" 42}}
           (drivers/parse-decision-sexpr "(decision (action verify) (outputs (answer 42)))")))
    (is (= {:action "verify" :outputs {"items" ["a" "b"]}}
           (drivers/parse-decision-sexpr "(decision (action verify) (outputs (items (list \"a\" \"b\"))))"))))
  (testing "verify composite answer written as (answer (k v) (k v)) parses to a map"
    (is (= {:action "verify"
            :outputs {"answer" {"acciones" ["write" "act"] "pregunta" "¿seguro?"}}}
           (drivers/parse-decision-sexpr
            "(decision (action verify) (outputs (answer (acciones (list \"write\" \"act\")) (pregunta \"¿seguro?\"))))"))))
  (testing "write carries a proposition target form"
    (is (= {:action "write"
            :target {:r "legos.onto/can-read" :a "agent.zero" :b "prueba"}}
           (drivers/parse-decision-sexpr
            "(decision (action write) (target (proposition legos.onto/can-read agent.zero \"prueba\")))"))))
  (testing "instructions carry the per-action templates"
    (is (clojure.string/includes? drivers/sexpr-instructions "(decision (action verify)"))
    (is (clojure.string/includes? drivers/sexpr-instructions "(proposition RELATION TERM VALUE)")))
  (testing "both protocols teach the cycle as a practice, without naming a piece"
    (doseq [text [drivers/sexpr-instructions drivers/prompt-instructions]]
      (is (clojure.string/includes? text "PREDICT"))
      (is (clojure.string/includes? text "Repetition alone is not a reason"))
      (is (not (re-find #"piece\.|lego\.encapsulate|lego\.inspect" text)))))
  (testing "duplicate field and wrong top form are rejected"
    (is (thrown? #?(:clj clojure.lang.ExceptionInfo :cljs js/Error)
                 (drivers/parse-decision-sexpr "(decision (action read) (action read))")))))

(deftest sexpr-driver-retries-once
  (let [{:keys [llm calls]} (scripted-llm ["prosa, no una forma"
                                            "(decision (action read) (target own))"])
        decide (drivers/make-sexpr-driver llm)]
    (is (= "read" (:action (decide {:step 1}))))
    (is (= 2 @calls))))

(def choice-policy {:id "p" :type :choice :question "¿Que target?"
                    :applies-to ["act"] :min-confidence 0.8
                    :alternatives {"safe" "piece.copy-text" "none" "piece.knowledge-read"}})

(deftest jev-driver-choice-stays-inside-the-declared-alternatives
  (let [{:keys [llm]} (scripted-llm ["{\"choice\":\"safe\",\"confidence\":0.9}"])
        jev-fn (drivers/make-jev-driver llm)
        result (jev-fn choice-policy {:action "act"})]
    (is (true? (:accepted result)))
    (is (= "safe" (:choice result)))))

(deftest jev-driver-out-of-vocabulary-choice-is-not-accepted
  (let [{:keys [llm]} (scripted-llm ["{\"choice\":\"invented-target\",\"confidence\":0.99}"])
        jev-fn (drivers/make-jev-driver llm)
        result (jev-fn choice-policy {:action "act"})]
    (is (false? (:accepted result)))))

(deftest explain-compose-assembles-cited-text-deterministically
  (let [out (explain-compose/execute {}
                             {:sources {:quotes [{:reference "Doc:a" :text "primero"}
                                                 {:reference "Doc:b" :text "segundo"}]}})]
    (is (= {"explanation" {"text" "primero\n\nsegundo" "cites" ["Doc:a" "Doc:b"]}} out))))

(deftest nested-composite-fields-parse-as-maps
  ;; live apos runs: an invariant written as ((what "w") (why "y") (at (step a) (input path)))
  ;; reached lego.encapsulate as a list, and was rejected as input-mismatch ~15 times
  (let [d (drivers/parse-decision-sexpr
           (str "(decision (action act) (target piece.lego-encapsulate)"
                " (inputs (abstraction (invariants (list ((what \"w\") (why \"y\") (at (step a) (input path))))))))"))]
    (is (= [{"what" "w" "why" "y" "at" {"step" "a" "input" "path"}}]
           (get-in d [:inputs "abstraction" "invariants"]))))
  (is (= ["a" "b" "c"] (get-in (drivers/parse-decision-sexpr "(decision (action act) (target p) (inputs (xs (list a b c))))")
                               [:inputs "xs"]))
      "a plain list stays a list"))


(deftest every-worked-example-in-the-protocol-parses-to-real-field-names
  ;; live: the example `(PORT (nested (list ...)))` was copied literally and every
  ;; map-typed input arrived as {"nested" ...}
  (let [prompt drivers/sexpr-instructions
        examples (re-seq #"\(decision [^\n]*\)" prompt)]
    (is (seq examples))
    (doseq [ex examples]
      (is (not (re-find #"nested" ex)) ex))))

(deftest composite-fields-keep-every-pair-at-any-depth
  ;; live: 26 rejections in a row, the agent's does_not_hold was parsed away
  (is (= {"abstraction" {"purpose" "p"
                         "conditions" {"holds" ["a"] "does_not_hold" ["b"]}}}
         (:inputs (drivers/parse-decision-sexpr
                   "(decision (action act) (target T) (inputs (abstraction (purpose \"p\") (conditions (holds (list \"a\")) (does_not_hold (list \"b\"))))))")))))

(deftest a-lone-composite-value-is-a-map
  ;; live: `(result (answer (step "copy") (port "value")))` arrived as a vector 15 times
  (is (= {"abstraction" {"purpose" "p" "result" {"answer" {"step" "copy" "port" "value"}}}}
         (:inputs (drivers/parse-decision-sexpr
                   "(decision (action act) (target T) (inputs (abstraction (purpose \"p\") (result (answer (step \"copy\") (port \"value\"))))))"))))
  (is (= {"abstraction" {"result" {"answer" {"step" "copy" "port" "value"} "other" {"input" "x"}}}}
         (:inputs (drivers/parse-decision-sexpr
                   "(decision (action act) (target T) (inputs (abstraction (result (answer (step \"copy\") (port \"value\")) (other (input \"x\"))))))"))))
  (testing "a plain list of strings stays a list"
    (is (= {"xs" ["a" "b" "c"]}
           (:inputs (drivers/parse-decision-sexpr "(decision (action act) (target T) (inputs (xs (\"a\" \"b\" \"c\"))))"))))))
