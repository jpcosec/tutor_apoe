(ns legos.registry.core-test
  "El registry por defecto se valida contra el contrato Piece al armarse:
   piezas con puertos duplicados rompen la construcción."
  (:require [clojure.test :refer [deftest is use-fixtures]]
            [legos.registry.core :as registry]
            [legos.world.interface :as world]))

(def ^:dynamic *world* nil)

(use-fixtures :once (fn [f] (binding [*world* (world/open-world ".")]
                              (try (f) (finally (world/close-world *world*))))))

(deftest default-registry-is-valid
  (let [reg (registry/make-registry {:world *world* :llm-fn (fn [_ _] "{}")})]
    (is (contains? reg "piece.fork"))
    (is (contains? reg "piece.decide"))))

(deftest fork-via-registry-saves-its-record
  (let [dir (str (babashka.fs/create-temp-dir {:prefix "legos-fork-rec-"}))
        db {:propositions [{:r "legos.onto/uses" :a {:term "agent.zero"} :b {:term "piece.decide"}}
                           {:r "legos.onto/uses" :a {:term "agent.zero"} :b {:term "piece.knowledge-read"}}
                           {:r "legos.onto/uses" :a {:term "agent.zero"} :b {:term "piece.goal-verify"}}
                           {:r "legos.onto/can-read" :a {:term "agent.zero"} :b "own"}]}
        reg (registry/make-registry {:world *world*
                                     :llm-fn (fn [_ _] "{}")
                                     :fork-opts {:db db
                                                 :records-dir dir
                                                 :driver (fn [_] {:action "verify" :outputs {"answer" 7}})}})
        piece (get reg "piece.fork")
        out ((:execute piece) {} {"goal" "contar" "agent-id" "agent.zero"})
        saved (babashka.fs/glob dir "*.edn")]
    (is (= 7 (get-in out ["fork" :answer "answer"])))
    (is (= 1 (count saved)) "el fork guarda su trace como record")
    (babashka.fs/delete-tree dir)))

(deftest a-broken-declaration-fails-at-assembly
  (let [dir (str (babashka.fs/create-temp-dir {:prefix "legos-reg-"}))]
    (try
      (babashka.fs/copy-tree "kimun" (str dir "/kimun"))
      (babashka.fs/delete-tree (str dir "/kimun/legos")) ; runtime assertions (K5) of live runs stay out
      (babashka.fs/copy-tree "components" (str dir "/components"))
      (babashka.fs/copy "kimun.lock.edn" (str dir "/kimun.lock.edn"))
      (babashka.fs/copy "revisions.lock" (str dir "/revisions.lock"))
      ;; the Self document of a lego loses its does_not: the registry must refuse to assemble
      (let [f (str dir "/components/copy-text/lego/piece.copy-text.self.md")]
        (spit f (clojure.string/replace (slurp f) #"(?s)does_not:.*?\n---" "---")))
      (let [w (world/open-world dir)]
        (try
          (is (= :legos.registry/invalid-piece
                 (try (registry/make-registry {:world w :llm-fn (fn [_ _] "{}")})
                      (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
                        (:type (ex-data e))))))
          (finally (world/close-world w))))
      (finally (babashka.fs/delete-tree dir)))))
