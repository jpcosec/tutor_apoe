(ns legos.agent.core-test
  "Materializacion de la composicion declarada: roles por capability
   prometida, callable restante y conexiones derivadas del protocolo."
  (:require [clojure.test :refer [deftest is testing]]
            [legos.agent.core :as agent]))

(def registry
  {"piece.decide" {:promises #{"decide"}}
   "piece.knowledge-read" {:promises #{"knowledge.read"}}
   "piece.knowledge-write" {:promises #{"knowledge.write"}}
   "piece.goal-verify" {:promises #{"goal.verify"}}
   "piece.copy-text" {:promises #{"copy.text"}
                      :inputs [{:name "text" :type "string"}]
                      :outputs [{:name "value" :type "string"}]}
   "piece.explain" {:promises #{"explain.compose"}
                    :inputs [{:name "text" :type "string"}]
                    :outputs [{:name "prose" :type "string"}]}})

(defn- uses-prop [agent-id piece-id]
  {:r "legos.onto/uses" :a {:term agent-id} :b {:term piece-id}})

(def base-db
  {:propositions (mapv #(uses-prop "agent.zero" %)
                       ["piece.decide" "piece.knowledge-read" "piece.knowledge-write"
                        "piece.goal-verify" "piece.copy-text"])})

(deftest roles-bind-by-promised-capability
  (let [{:keys [roles callable]} (agent/materialize-agent base-db "agent.zero" registry)]
    (is (= {"decide" "piece.decide"
            "knowledge.read" "piece.knowledge-read"
            "knowledge.write" "piece.knowledge-write"
            "goal.verify" "piece.goal-verify"}
           roles))
    (is (= #{"piece.copy-text"} (set (keys callable))))))

(deftest fixed-protocol-connections-are-derived
  (let [{:keys [connections]} (agent/materialize-agent base-db "agent.zero" registry)]
    (is (contains? (set connections) ["decide" "decision" "knowledge.read" "reference"]))
    (is (contains? (set connections) ["knowledge.read" "value" "decide" "view"]))
    (is (contains? (set connections) ["decide" "decision" "knowledge.write" "reference"]))
    (is (contains? (set connections) ["decide" "decision" "piece.copy-text" "inputs"]))
    (is (contains? (set connections) ["piece.copy-text" "outputs" "decide" "view"]))))

(deftest missing-required-role-fails-closed
  (let [db {:propositions (mapv #(uses-prop "a" %)
                                ["piece.decide" "piece.goal-verify"])}]
    (is (= :legos.agent/composition-role
           (try (agent/materialize-agent db "a" registry)
                (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
                  (:type (ex-data e))))))))

(deftest unknown-wired-piece-fails-closed
  (let [db {:propositions [(uses-prop "agent.zero" "piece.ghost")]}]
    (is (= :legos.agent/unknown-piece
           (try (agent/materialize-agent db "agent.zero" registry)
                (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
                  (:type (ex-data e))))))))

(deftest declared-scopes-come-from-the-graph
  (let [extra [{:r "legos.onto/can-read" :a {:term "agent.zero"} :b "own"}
               {:r "legos.onto/can-write" :a {:term "agent.zero"} :b "own"}
               {:r "legos.onto/can-read" :a {:term "otro"} :b "secreto"}]
        db (update base-db :propositions into extra)
        {:keys [scopes]} (agent/materialize-agent db "agent.zero" registry)]
    (is (= {:read ["own"] :write ["own"]} scopes))))

(deftest uses-of-reads-only-the-agent-edges
  (is (= ["piece.decide" "piece.knowledge-read" "piece.knowledge-write"
          "piece.goal-verify" "piece.copy-text"]
         (agent/uses-of base-db "agent.zero"))))
