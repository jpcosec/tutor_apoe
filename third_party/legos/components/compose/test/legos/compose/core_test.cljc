(ns legos.compose.core-test
  (:require [clojure.test :refer [deftest is testing]]
            [legos.compose.interface :as compose]))

(def contracts
  {"piece.read" {:inputs [{:name "path" :type "string"}] :outputs [{:name "content" :type "string"} {:name "n" :type "int"}]}
   "piece.count" {:inputs [{:name "text" :type "string"}] :outputs [{:name "lines" :type "int"}]}
   "piece.any" {:inputs [{:name "v" :type "any"}] :outputs [{:name "v" :type "any"}]}})

(def reg
  {"piece.read" {:execute (fn [_ {:strs [path]}] {"content" (str "a\nb\n" path) "n" 3})}
   "piece.count" {:execute (fn [_ {:strs [text]}] {"lines" (count (clojure.string/split-lines text))})}})

(def good
  {:inputs [{:name "path" :type "string"}]
   :outputs [{:name "lines" :type "int"}]
   :steps [{:step "a" :piece "piece.read" :bindings {"path" {:input "path"}}}
           {:step "b" :piece "piece.count" :bindings {"text" {:step "a" :port "content"}}}]
   :result {"lines" {:step "b" :port "lines"}}})

(defn- ex-type [f] (try (f) nil (catch clojure.lang.ExceptionInfo e [(:type (ex-data e)) (ex-message e)])))

(deftest valid-composition-runs
  (is (= good (compose/validate-composition "piece.t" good contracts (constantly nil))))
  (is (= {"lines" 3} (compose/run-composition good reg {} {"path" "x"} "piece.t"))))

(deftest rejects-ports-and-types-before-running
  (let [v #(compose/validate-composition "piece.t" % contracts (constantly nil))]
    (testing "puerto de salida inexistente"
      (let [[t m] (ex-type #(v (assoc-in good [:steps 1 :bindings "text"] {:step "a" :port "nope"})))]
        (is (= :legos.compose/port-mismatch t))
        (is (re-find #"step 'a'.*no output port 'nope'" m))))
    (testing "puerto de entrada inexistente"
      (is (= :legos.compose/port-mismatch
             (first (ex-type #(v (assoc-in good [:steps 1 :bindings] {"zzz" {:step "a" :port "content"}})))))))
    (testing "tipo incompatible, con esperado y recibido"
      (let [[t m] (ex-type #(v (assoc-in good [:steps 1 :bindings "text"] {:step "a" :port "n"})))]
        (is (= :legos.compose/port-mismatch t))
        (is (re-find #"\"int\" received, \"string\" expected" m))))
    (testing "result contra outputs declarados"
      (is (= :legos.compose/port-mismatch
             (first (ex-type #(v (assoc good :outputs [{:name "lines" :type "string"}])))))))
    (testing "input de la tool inexistente"
      (is (= :legos.compose/port-mismatch
             (first (ex-type #(v (assoc-in good [:steps 0 :bindings "path"] {:input "otro"})))))))
    (testing "any acepta todo como entrada, pero no es comodin como salida"
      (is (some? (v {:inputs [{:name "x" :type "string"}] :outputs [{:name "o" :type "any"}]
                     :steps [{:step "a" :piece "piece.any" :bindings {"v" {:input "x"}}}]
                     :result {"o" {:step "a" :port "v"}}})))
      (is (= :legos.compose/port-mismatch
             (first (ex-type #(v {:inputs [{:name "x" :type "string"}] :outputs [{:name "o" :type "int"}]
                                  :steps [{:step "a" :piece "piece.any" :bindings {"v" {:input "x"}}}]
                                  :result {"o" {:step "a" :port "v"}}}))))))
    (testing "pieza desconocida"
      (is (= :legos.compose/unknown-piece
             (first (ex-type #(v (assoc-in good [:steps 0 :piece] "piece.nope")))))))))

(deftest composition-is-fractal-and-cycles-are-rejected
  (let [compositions {"piece.inner" good}
        contracts' (assoc contracts "piece.inner" {:inputs (:inputs good) :outputs (:outputs good)})
        outer {:inputs [{:name "p" :type "string"}] :outputs [{:name "k" :type "int"}]
               :steps [{:step "i" :piece "piece.inner" :bindings {"path" {:input "p"}}}]
               :result {"k" {:step "i" :port "lines"}}}]
    (is (some? (compose/validate-composition "piece.outer" outer contracts' compositions)))
    (testing "directa"
      (is (= :legos.compose/cycle
             (first (ex-type #(compose/validate-composition "piece.inner" outer contracts' compositions))))))
    (testing "indirecta"
      (let [comps {"piece.a" {:steps [{:piece "piece.b"}]} "piece.b" {:steps [{:piece "piece.c"}]}}
            cs (assoc contracts' "piece.a" {:inputs [] :outputs []} "piece.b" {:inputs [] :outputs []} "piece.c" {:inputs [] :outputs []})
            spec {:inputs [] :outputs [] :steps [{:step "s" :piece "piece.a"}] :result {}}]
        (is (= :legos.compose/cycle
               (first (ex-type #(compose/validate-composition "piece.c" spec cs comps)))))))))

;; --- tipos estructurales (PLAN 24) ------------------------------------------

(def quote-t {:kind "record" :name "quote"
              :fields [{:name "reference" :type "string" :required true}
                       {:name "text" :type "string" :required true}]})
(def quotes-t {:kind "list" :name "quotes" :items quote-t})
(def sources-t {:kind "record" :name "sources" :fields [{:name "quotes" :type quotes-t :required true}]})

(deftest port-compatible-is-structural-with-no-implicit-wildcard
  (testing "primitivos: solo iguales; any solo como entrada"
    (is (compose/port-compatible? "string" "string"))
    (is (not (compose/port-compatible? "string" "number")))
    (is (compose/port-compatible? "number" "any"))
    (is (not (compose/port-compatible? "any" "number")) "any como salida no es comodin")
    (is (not (compose/port-compatible? "object" "string")) "object ya no es comodin")
    (is (not (compose/port-compatible? nil "string")) "sin tipo no es comodin"))
  (testing "registro: campos requeridos con tipos compatibles, recursivo"
    (is (compose/port-compatible? sources-t sources-t))
    (let [wider (update sources-t :fields conj {:name "note" :type "string" :required false})
          missing {:kind "record" :name "x" :fields []}
          wrong (assoc-in sources-t [:fields 0 :type] "string")
          opt (assoc-in sources-t [:fields 0 :required] false)
          deep (assoc-in sources-t [:fields 0 :type :items :fields 1 :type] "number")]
      (is (compose/port-compatible? wider sources-t) "campos de mas en la salida no estorban")
      (is (not (compose/port-compatible? missing sources-t)))
      (is (re-find #"missing required field 'quotes'" (compose/type-problem missing sources-t)))
      (is (not (compose/port-compatible? wrong sources-t)))
      (is (not (compose/port-compatible? opt sources-t)) "un campo opcional no alimenta uno requerido")
      (is (re-find #"items: .*field 'text'" (compose/type-problem deep sources-t)) "baja hasta el campo anidado")))
  (testing "listas: items compatibles; una lista alimenta un array, no al reves"
    (is (compose/port-compatible? quotes-t "array"))
    (is (not (compose/port-compatible? "array" quotes-t)))
    (is (not (compose/port-compatible? quotes-t {:kind "list" :name "n" :items "number"})))))

(deftest a-binding-between-structured-ports-is-checked-by-structure
  (let [cs {"piece.make" {:inputs [{:name "q" :type "string"}] :outputs [{:name "sources" :type sources-t}]}
            "piece.use" {:inputs [{:name "sources" :type sources-t}] :outputs [{:name "n" :type "number"}]}
            "piece.bad" {:inputs [{:name "sources" :type "string"}] :outputs [{:name "n" :type "number"}]}}
        spec (fn [use] {:inputs [{:name "q" :type "string"}] :outputs [{:name "n" :type "number"}]
                        :steps [{:step "a" :piece "piece.make" :bindings {"q" {:input "q"}}}
                                {:step "b" :piece use :bindings {"sources" {:step "a" :port "sources"}}}]
                        :result {"n" {:step "b" :port "n"}}})]
    (is (some? (compose/validate-composition "piece.t" (spec "piece.use") cs (constantly nil))))
    (let [[t m] (ex-type #(compose/validate-composition "piece.t" (spec "piece.bad") cs (constantly nil)))]
      (is (= :legos.compose/port-mismatch t))
      (is (re-find #"\"sources\" received, \"string\" expected" m)))))

(deftest inputs-are-checked-against-their-types-before-execute
  (let [ports [{:name "sources" :type sources-t} {:name "limit" :type "number"}]
        mismatch (fn [inputs] (ex-type #(compose/check-inputs! "piece.x" ports inputs)))]
    (is (= {"sources" {"quotes" [{"reference" "r" "text" "t"}]}} (compose/check-inputs! "piece.x" ports {"sources" {"quotes" [{"reference" "r" "text" "t"}]}})))
    (is (some? (compose/check-inputs! "piece.x" ports {:sources {:quotes [{:reference "r" :text "t"}]} :limit "10"})) "keywords and numeric text are fine")
    (is (some? (compose/check-inputs! "piece.x" ports {"sources" "{\"quotes\": []}"})) "a serialized structure is the piece's to parse")
    (let [[t m] (mismatch {"sources" [{"reference" "r"}]})]
      (is (= :legos.contract/input-mismatch t))
      (is (re-find #"sources: expected a map" m) "a list where a map is declared"))
    (let [[t m] (mismatch {"sources" {"quotes" [{"reference" "r"}]}})]
      (is (= :legos.contract/input-mismatch t))
      (is (re-find #"sources\.quotes\.\[0\]\.text: missing required field" m) "names the missing field with its path"))
    ;; live explain-real: 7 rejections in a row that never said what arrived
    (let [[_ m] (mismatch {"sources" {"citas" [{"reference" "r" "text" "t"}]}})]
      (is (re-find #"the map has keys \[\"citas\"\]" m) "says which keys the map had")
      (is (re-find #"Expected \{" m) "shows the expected shape")
      (is (re-find #"got \{\"sources\" \{\"citas\"" m) "and what arrived"))
    (let [[_ m] (mismatch {"sources" {"quotes" "nope"}})] (is (re-find #"expected a list of quote" m)))
    (let [[_ m] (mismatch {"limit" "many"})] (is (re-find #"limit: expected a number" m)))
    (is (some? (compose/check-inputs! "piece.x" ports {})) "what does not arrive is not checked here")))

(deftest a-malformed-binding-says-what-arrived
  ;; live: `(text (step "read" "content"))` arrived as ["step" "read" "content"] and was
  ;; reported as "step '' does not exist"
  (let [[t m] (ex-type #(compose/validate-composition "piece.t"
                                                      (assoc-in good [:steps 1 :bindings "text"] ["step" "a" "content"])
                                                      contracts (constantly nil)))]
    (is (= :legos.compose/port-mismatch t))
    (is (re-find #"a binding is \{step S, port P\}" m))
    (is (re-find #"got \[\"step\" \"a\" \"content\"\]" m))))
