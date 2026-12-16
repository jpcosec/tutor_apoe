(ns legos.lego-encapsulate.core-test
  "Completion test del lego lego.encapsulate: la reflexion se contrasta con los
   records (funcion pura sobre records a mano) y las entradas mal formadas se
   rechazan antes de tocar nada. El camino completo (proyecto temporal, turnos
   guionados, escritura, undo) esta en projects/legos/test/legos/reflection_test."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [legos.lego-encapsulate.core :as core]
            [legos.lego-encapsulate.render :as render]
            [legos.lego-encapsulate.interface :as encapsulate]))

(defn- record
  "A record whose turn read `path` then copied the text, with `limit` fixed."
  [path content]
  {:events [{:step 1 :kind "tool" :data {:target "piece.fs-read" :inputs {"path" path "limit" 100}
                                         :outputs {"content" content "hash" (str "h-" path)}}}
            {:step 2 :kind "tool" :data {:target "piece.copy-text" :inputs {"text" content}
                                         :outputs {"value" content}}}]})

(def ^:private runs
  [{:record "run-a" :run (legos.lego-encapsulate.contrast/run-of (record "a.txt" "1: alpha"))}
   {:record "run-b" :run (legos.lego-encapsulate.contrast/run-of (record "b.txt" "1: beta"))}])

(defn- abstraction [& {:as over}]
  (merge {"purpose" "read a file and copy its numbered text"
          "parameters" [{"name" "path" "type" "string" "why" "which file"}]
          "invariants" [{"what" "reads at most 100 lines" "why" "bounded output" "at" {"step" "a" "input" "limit"}}]
          "conditions" {"holds" ["text files"] "does_not_hold" ["binary files"]}
          "steps" [{"step" "a" "piece" "piece.fs-read" "why" "gets the text" "bindings" {"path" {"input" "path"}} "inputs" {"limit" 100}}
                   {"step" "b" "piece" "piece.copy-text" "why" "hands the text over" "bindings" {"text" {"step" "a" "port" "content"}}}]
          "result" {"value" {"step" "b" "port" "value"}}}
         over))

(defn- kinds [abs] (set (map :kind (:findings (encapsulate/contrast abs runs)))))

(deftest reflection-is-contrasted-tested-and-only-then-encapsulated
  (testing "a reflection that matches the evidence yields no finding and one case per record"
    (let [r (encapsulate/contrast (abstraction) runs)]
      (is (= [] (:findings r)))
      (is (pos? (:checks r)))
      (is (= [{:source "run-a" :inputs {"path" "a.txt"} :expect {"value" "1: alpha"}}
              {:source "run-b" :inputs {"path" "b.txt"} :expect {"value" "1: beta"}}]
             (:cases r)))))
  (testing "an invariant that varied between the records is contradicted, saying where and with what"
    (let [r (encapsulate/contrast (abstraction "invariants" [{"what" "always reads a.txt" "why" "x" "at" {"step" "a" "input" "path"}}]) runs)
          f (first (:findings r))]
      (is (= :invariant-varied (:kind f)))
      (is (str/includes? (:evidence f) "run-a"))
      (is (str/includes? (:evidence f) "b.txt"))))
  (testing "a parameter that no step takes, or that never varied, is contradicted"
    (is (contains? (kinds (abstraction "parameters" [{"name" "path" "type" "string" "why" "x"} {"name" "ghost" "type" "string" "why" "x"}]))
                   :parameter-unused))
    (is (empty? (kinds (abstraction))) "sanity: the valid abstraction has no finding at all")
    ;; the same file twice: with this evidence `path` is an invariant, not a parameter
    (let [same [{:record "r1" :run (legos.lego-encapsulate.contrast/run-of (record "a.txt" "1: alpha"))}
                {:record "r2" :run (legos.lego-encapsulate.contrast/run-of (record "a.txt" "1: alpha"))}]]
      (is (contains? (set (map :kind (:findings (encapsulate/contrast (abstraction) same)))) :parameter-constant))))
  (testing "a step or a binding the evidence does not support is contradicted"
    (is (contains? (kinds (abstraction "steps" [{"step" "a" "piece" "piece.fs-read" "why" "x" "bindings" {"path" {"input" "path"}} "inputs" {"limit" 100}}
                                               {"step" "z" "piece" "piece.fs-write" "why" "y" "bindings" {"content" {"step" "a" "port" "content"}}}]))
                   :step-not-in-evidence))
    (is (contains? (kinds (abstraction "steps" [{"step" "a" "piece" "piece.fs-read" "why" "x" "bindings" {"path" {"input" "path"}} "inputs" {"limit" 100}}
                                               {"step" "b" "piece" "piece.copy-text" "why" "y" "bindings" {"text" {"step" "a" "port" "hash"}}}]))
                   :binding-unsupported))
    (is (contains? (kinds (abstraction "steps" [{"step" "a" "piece" "piece.fs-read" "why" "x" "bindings" {"path" {"input" "path"}} "inputs" {"limit" 7}}
                                               {"step" "b" "piece" "piece.copy-text" "why" "y" "bindings" {"text" {"step" "a" "port" "content"}}}]))
                   :literal-varied)))
  (testing "the rejection text names each claim against its record"
    (let [msg (encapsulate/contrast (abstraction "invariants" [{"what" "always reads a.txt" "why" "x" "at" {"step" "a" "input" "path"}}]) runs)]
      (is (str/includes? (legos.lego-encapsulate.contrast/explain (:findings msg)) "you said"))))
  (testing "malformed inputs are refused before anything happens"
    (let [err (fn [inputs] (try (encapsulate/execute {} inputs) nil
                                (catch clojure.lang.ExceptionInfo e (ex-data e))))]
      (is (= :legos.reflect/malformed (:type (err {}))))
      (is (= :legos.reflect/malformed
             (:type (err {"id" "x" "capability" "a.b" "need" {"kind" "reuse" "task" "t"} "evidence" ["only-one"]
                          "abstraction" (abstraction) "prediction" {"inputs" {"path" "c.txt"} "expect" {"value" "1: gamma"}}}))))
      (is (= :legos.reflect/malformed
             (:type (err {"id" "x" "capability" "decide" "need" {"kind" "reuse" "task" "t"} "evidence" ["a" "b"]
                          "abstraction" (abstraction) "prediction" {"inputs" {} "expect" {"value" 1}}})))
          "a loop role capability is refused")
      (is (= :legos.reflect/malformed
             (:type (err {"id" "x" "capability" "a.b" "need" {"kind" "because" "task" "t"} "evidence" ["a" "b"]
                          "abstraction" (abstraction) "prediction" {"inputs" {} "expect" {"value" 1}}})))
          "no need, no encapsulation")
      ;; live apos-undo: the model sent the abstraction as a list and the piece crashed
      ;; the whole turn (Key must be integer) instead of rejecting it
      (doseq [bad [[(abstraction)] "just a sentence" 42]]
        (is (= :legos.reflect/malformed
               (:type (err {"id" "x" "capability" "a.b" "need" {"kind" "reuse" "task" "t"} "evidence" ["a" "b"]
                            "abstraction" bad "prediction" {"inputs" {} "expect" {"value" 1}}})))
            (str "a non-map abstraction is malformed: " (pr-str bad)))))))

;; --- tipos declarados (PLAN 24) ------------------------------------------------

(def ^:private sources-t
  {:kind "record" :name "explain-sources" :term "type.explain-sources"
   :fields [{:name "quotes" :type "array" :required true}]})

(deftest a-parameter-without-a-primitive-type-takes-the-type-of-the-port-it-feeds
  (let [reg {"piece.use" {:inputs [{:name "sources" :type sources-t}] :outputs [{:name "n" :type "number"}]}
             "piece.free" {:inputs [{:name "v" :type "string"}] :outputs [{:name "out" :type sources-t}]}}
        spec (#'core/->spec {"parameters" [{"name" "s" "type" "object" "why" "what to use"}
                                           {"name" "loose" "why" "feeds nothing"}]
                             "steps" [{"step" "a" "piece" "piece.use" "bindings" {"sources" {"input" "s"}}}
                                      {"step" "b" "piece" "piece.free" "bindings" {}}]
                             "result" {"n" {"step" "a" "port" "n"} "o" {"step" "b" "port" "out"}}}
                            reg)]
    (is (= sources-t (:type (first (:inputs spec)))) "the structure travels with the parameter")
    (is (= "any" (:type (second (:inputs spec)))))
    (is (str/includes? (:why (second (:inputs spec))) "feeds no typed port") "an any parameter says why")
    (is (= ["number" sources-t] (mapv :type (:outputs spec))))))

(deftest the-declaration-of-a-composed-lego-names-declared-types
  (let [decl (render/declaration {:id "x" :capability "x.y" :effects #{"none"}
                                  :inputs [{:name "sources" :type sources-t} {:name "free" :type "any" :why "the caller decides"}]
                                  :outputs [{:name "n" :type "number"}]})]
    (is (str/includes? decl "(port-type piece.x.in.sources type.explain-sources)"))
    (is (str/includes? decl "(port-type piece.x.out.n legos.onto/number)"))
    (is (str/includes? decl "(why-any piece.x.in.free \"the caller decides\")") "any carries its reason into the graph")))

(deftest a-relational-invariant-is-checked-record-by-record
  ;; live apos-reflect: the agent said "the text handed over is the content fs.read returned"
  ;; (a relation, true in every record) and was rejected as a constant that varied
  (let [rel {"what" "hands over exactly what was read" "why" "copy-text does not transform"
             "at" {"step" "b" "input" "text"} "same_as" {"step" "a" "output" "content"}}]
    (is (empty? (kinds (abstraction "invariants" [rel]))) "true in every record: not contradicted")
    (is (= #{:invariant-broken}
           (kinds (abstraction "invariants" [(assoc rel "same_as" {"step" "a" "input" "path"})])))
        "a relation the evidence breaks is rejected, citing the record")
    (is (str/includes? (legos.lego-encapsulate.contrast/explain
                        (:findings (encapsulate/contrast (abstraction "invariants" [(dissoc rel "same_as")]) runs)))
                       "same_as")
        "a constant claim that varied tells the agent how to state a relation")))

(deftest a-malformed-rejection-shows-what-arrived
  (let [msg (try (encapsulate/execute {} {"id" "Read And Copy" "capability" "a.b" "need" {"kind" "reuse" "task" "t"}
                                          "evidence" ["a" "b"] "abstraction" (abstraction)
                                          "prediction" {"inputs" {} "expect" {"value" 1}}})
                 nil
                 (catch clojure.lang.ExceptionInfo e (ex-message e)))]
    (is (str/includes? (str msg) "got: \"Read And Copy\""))))


(deftest a-malformed-result-shows-what-arrived
  ;; live: three rejections of `abstraction.result` the agent could not see, then it
  ;; answered "deshecho" without having undone anything
  (let [msg (try (encapsulate/execute {} {"id" "read-and-copy" "capability" "a.b" "need" {"kind" "reuse" "task" "t"}
                                          "evidence" ["a" "b"] "abstraction" (assoc (abstraction) "result" ["text"])
                                          "prediction" {"inputs" {} "expect" {"value" 1}}})
                 nil
                 (catch clojure.lang.ExceptionInfo e (ex-message e)))]
    (is (str/includes? (str msg) "abstraction.result"))
    (is (str/includes? (str msg) "got: [\"text\"]"))))
