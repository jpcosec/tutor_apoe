(ns legos.fork.core-test
  "Forks: sub-turno delegado cuyo padre solo ve el resumen comprimido,
   persistencia en grafo y guarda de profundidad. Sin sesion Kimun."
  (:require [clojure.test :refer [deftest is testing]]
            [legos.fork.core :as fork]
            [legos.fork.interface :as fork-lego]
            [legos.goal-verify.interface :as goal-verify]))

(def db
  {:propositions
   (into (mapv (fn [p] {:r "legos.onto/uses" :a {:term "agent.zero"} :b {:term p}})
               ["piece.decide" "piece.knowledge-read" "piece.goal-verify"])
         [{:r "legos.onto/can-read" :a {:term "agent.zero"} :b "own"}])})

(defn- registry []
  {"piece.decide" {:promises #{"decide"}}
   "piece.knowledge-read" {:promises #{"knowledge.read"}
                            :execute (fn [_ {:keys [target]}]
                                       {:reference target :outcome "unico"
                                        :documents [{:r "legos.onto/uses" :a {:term target}}]})}
   "piece.goal-verify" {:promises #{"goal.verify"}
                         :execute (fn [ctx i] (goal-verify/execute (assoc ctx :query-fn (fn [_] true)) i))}})

(defn- scripted [decisions]
  (let [q (atom (seq decisions))]
    (fn [_view]
      (let [d (first @q)] (swap! q rest) d))))

(deftest fork-returns-only-the-compressed-summary
  (let [summary (fork/run-fork {:registry (registry)
                                :db db
                                :driver (scripted [{:action "read" :target "agent.zero"}
                                                     {:action "verify" :outputs {"answer" 42}}])
                                :agent-id "agent.zero"
                                :parent-agent-id "agent.zero"}
                               {}
                               {:goal "contar piezas"})]
    (is (= :success (:status summary)))
    (is (= {"answer" 42} (:answer summary)))
    (is (= ["agent.zero"] (:refs-read summary)))
    (is (clojure.string/starts-with? (:fork-id summary) "fork-"))
    (is (string? (:summary summary)))
    (is (not (contains? summary :events)) "el padre no ve el trace del hijo")))

(deftest fork-depth-guard
  (is (= :legos.fork/max-depth
         (try (fork/run-fork {:registry (registry) :db db :max-depth 2}
                             {:fork-depth 3}
                             {:goal "x"})
              (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
                (:type (ex-data e)))))))

(deftest fork-piece-executes-through-run-fork
  (let [out (fork-lego/execute {:registry (registry)
                                :fork-opts {:db db
                                            :driver (scripted [{:action "verify"
                                                                :outputs {"answer" "ok"}}])}}
                               {"goal" "saludar" "agent-id" "agent.zero"})]
    (is (= "ok" (get-in out ["fork" :answer "answer"])))))

(deftest a-fork-names-the-record-it-left
  ;; live APOS tasks: the agent had to deduce each fork's record id from a file name to cite it as evidence
  (let [dir (str (java.nio.file.Files/createTempDirectory "fork-rec" (make-array java.nio.file.attribute.FileAttribute 0)))
        summary (fork/run-fork {:registry (registry) :db db :records-dir dir
                                :driver (scripted [{:action "verify" :outputs {"answer" 1}}])
                                :agent-id "agent.zero" :parent-agent-id "agent.zero"}
                               {} {:goal "uno"})]
    (is (string? (:record summary)))
    (is (.exists (java.io.File. dir (str (:record summary) ".edn"))) "the cited id is the record on disk")))

