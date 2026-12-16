(ns legos.loop.runtime-test
  "El loop completo con mundo falso: exploracion read->act->verify,
   rechazo Jev antes de escribir, grant de llamador denegado y presupuesto
   agotado con fallback. Sin sesion Kimun: piezas fake en memoria."
  (:require [clojure.test :refer [deftest is testing]]
            [legos.llm.interface :as llm]
            [legos.loop.core :as loop]
            [legos.copy-text.interface :as copy-text]
            [legos.goal-verify.interface :as goal-verify]))

(defn- scripted-driver [decisions]
  (let [q (atom (seq decisions))]
    (fn [_view]
      (let [d (first @q)]
        (swap! q rest)
        d))))

(defn- registry [store]
  {"piece.decide" {:promises #{"decide"}}
   "piece.knowledge-read" {:promises #{"knowledge.read"}
                            :execute (fn [_ {:keys [target]}]
                                       {:reference target :outcome "unico"
                                        :documents [{:term target}]})}
   "piece.knowledge-write" {:promises #{"knowledge.write"}
                             :execute (fn [_ {:keys [target]}]
                                        (swap! store conj target)
                                        {:reference target :outcome "written"})}
   "piece.goal-verify" {:id "piece.goal-verify" :promises #{"goal.verify"}
                       :execute (fn [ctx inputs] (goal-verify/execute (assoc ctx :query-fn (fn [term] (= "own" term))) inputs))}
   "piece.copy-text" {:id "piece.copy-text" :promises #{"copy.text"}
                      :inputs [{:name "text" :type "string"}] :outputs [{:name "value" :type "string"}]
                      :execute copy-text/execute}})

(def db
  {:propositions (mapv (fn [p] {:r "legos.onto/uses" :a {:term "agent.zero"} :b {:term p}})
                       ["piece.decide" "piece.knowledge-read" "piece.knowledge-write"
                        "piece.goal-verify" "piece.copy-text"])})

(def agent-def {:id "agent.zero" :read ["own"] :write ["own"]
                :max-steps 6 :fallback "sin resultado verificado"})

(defn- run [driver & [extra]]
  (let [store (atom [])]
    [(loop/run-agent (merge {:db db :agent-def agent-def
                             :registry (registry store)
                             :driver driver
                             :goal {:criteria [{:name "answer" :path ["answer"]
                                                :operator :equals :expected 42}]}
                             :caller-grants {:read #{"own"} :write #{"own"}}}
                            extra))
     store]))

(deftest explore-read-act-verify
  (let [[res _] (run (scripted-driver
                      [{:action "read" :target "own"}
                       {:action "act" :target "piece.copy-text" :inputs {:text "hola"}}
                       {:action "verify" :outputs {"answer" 42}}]))]
    (is (= :success (:status res)))
    (is (= {"answer" 42} (:result res)))
    (is (= ["knowledge_read" "tool" "goal_check"]
           (mapv :kind (:events res))))))

(deftest the-turn-carries-its-execution-id-and-activities
  (let [sink-seen (atom nil)
        reg (assoc (registry (atom []))
                   "piece.copy-text" {:promises #{"copy.text"} :inputs [{:name "text" :type "string"}]
                                      :outputs [{:name "value" :type "string"}]
                                      :execute (fn [ctx _]
                                                 (reset! sink-seen (select-keys ctx [:execution-id :agent-id]))
                                                 (swap! (:activity-sink ctx) conj {:id "act-x-1" :group (:execution-id ctx)})
                                                 {"value" "ok"})})
        res (loop/run-agent {:db db :agent-def agent-def :registry reg
                             :driver (scripted-driver [{:action "read" :target "own"}
                                                       {:action "act" :target "piece.copy-text" :inputs {:text "a"}}
                                                       {:action "verify" :outputs {"answer" 42}}])
                             :goal {:criteria [{:name "answer" :path ["answer"] :operator :equals :expected 42}]}
                             :caller-grants {:read #{"own"} :write #{"own"}}})]
    (is (= :success (:status res)))
    (is (string? (:execution-id res)))
    (is (= (:execution-id res) (:execution-id @sink-seen)))
    (is (= "agent.zero" (:agent-id @sink-seen)))
    (is (= ["act-x-1"] (mapv :id (:activities res))))))

(deftest jev-rejection-prevents-the-write
  (let [[res store] (run (scripted-driver
                          [{:action "write" :target {:scope "own"}}
                           {:action "verify" :outputs {"answer" 42}}])
                         {:jev-policy {:id "p" :type :choice :applies-to ["write"]
                                       :min-confidence 0.9}
                          :jev-fn (fn [_ _ & _ctx] {:accepted true :certainty 0.1})})]
    (is (= :success (:status res)))
    (is (empty? @store))
    (is (some #(= "jev_rejected" (:kind %)) (:events res)))))

(deftest caller-grant-denial-prevents-the-write
  (let [[res store] (run (scripted-driver
                          [{:action "write" :target {:scope "own"}}
                           {:action "verify" :outputs {"answer" 42}}])
                         {:caller-grants {:read #{"own"} :write #{}}})]
    (is (= :success (:status res)))
    (is (empty? @store))
    (is (some #(= "grant_denied" (:kind %)) (:events res)))))

(deftest bindings-feed-tool-outputs-forward
  (let [[res _] (run (scripted-driver
                      [{:action "act" :target "piece.copy-text" :inputs {:text "hola"}}
                       {:action "act" :target "piece.copy-text"
                        :bindings {:text {:step 1 :port "value"}}}
                       {:action "verify" :outputs {"answer" 42}}]))]
    (is (= :success (:status res)))
    (is (= "hola" (get-in res [:events 1 :data :inputs :text])))))

(deftest backend-domain-errors-become-recoverable-observations
  (testing "un error de dominio del backend (kimun :graph/*) no aborta el turno: queda como evento issue y el driver se recupera"
    (let [reg (assoc (registry (atom []))
                     "piece.knowledge-write"
                     {:promises #{"knowledge.write"}
                      :execute (fn [_ _ & _ctx] (throw (ex-info "undeclared relation `legos.onto/answer`"
                                                          {:type :graph/undeclared-relation})))})
          res (loop/run-agent {:db db :agent-def agent-def :registry reg
                               :driver (scripted-driver
                                        [{:action "write" :target {:r "legos.onto/answer" :a "agent.zero" :b 42}}
                                         {:action "verify" :outputs {"answer" 42}}])
                               :goal {:criteria [{:name "answer" :path ["answer"]
                                                  :operator :equals :expected 42}]}
                               :caller-grants {:read #{"own"} :write #{"own"}}})]
      (is (= :success (:status res)))
      (is (some #(and (= "issue" (:kind %))
                      (= :graph/undeclared-relation (get-in % [:data :code])))
                (:events res))))))

(deftest view-carries-real-tool-contracts
  (testing "el driver ve los puertos declarados de cada tool: nunca debe inventarlos"
    (let [seen (atom nil)
          store (atom [])
          res (loop/run-agent {:db db :agent-def agent-def :registry (registry store)
                               :driver (fn [view]
                                         (reset! seen view)
                                         {:action "verify" :outputs {"answer" 42}})
                               :goal {:criteria [{:name "answer" :path ["answer"]
                                                  :operator :equals :expected 42}]}})]
      (is (= :success (:status res)))
      (let [tools (get-in @seen [:knowledge :tools])
            copy (first (filter #(= "piece.copy-text" (:id %)) tools))]
        (is (some? copy))
        (is (= [{:name "text" :type "string"}] (:inputs copy)))))))

(deftest repeated-rejected-decision-is-blocked-without-burning-jev
  (let [jev-calls (atom 0)
        store (atom [])
        res (loop/run-agent {:db db :agent-def agent-def
                             :registry (registry store)
                             :driver (scripted-driver
                                      [{:action "write" :target {:scope "own"}}
                                       {:action "write" :target {:scope "own"}}
                                       {:action "verify" :outputs {"answer" 42}}])
                             :goal {:criteria [{:name "answer" :path ["answer"]
                                                :operator :equals :expected 42}]}
                             :caller-grants {:read #{"own"} :write #{"own"}}
                             :jev-policy {:id "p" :type :choice :applies-to ["write"]
                                          :min-confidence 0.9 :alternatives {"authorized" "ok" "none" "no"}}
                             :jev-fn (fn [_ _ & _] (swap! jev-calls inc)
                                       {:accepted true :certainty 0.1})})]
    (is (= :success (:status res)))
    (is (= 1 @jev-calls) "la segunda vez ni siquiera llega a Jev")
    (is (some #(= "repeat_blocked" (:kind %)) (:events res)))
    (is (empty? @store))))

(deftest repeated-reads-hit-the-cache
  (let [reads (atom 0)
        store (atom [])
        reg (assoc (registry store)
                   "piece.knowledge-read"
                   {:promises #{"knowledge.read"}
                    :execute (fn [_ {:keys [target]}]
                               (swap! reads inc)
                               {:reference target :outcome "unico" :documents []})})
        res (loop/run-agent {:db db :agent-def agent-def :registry reg
                             :driver (scripted-driver
                                      [{:action "read" :target "own"}
                                       {:action "read" :target "own"}
                                       {:action "verify" :outputs {"answer" 42}}])
                             :goal {:criteria [{:name "answer" :path ["answer"]
                                                :operator :equals :expected 42}]}})]
    (is (= :success (:status res)))
    (is (= 1 @reads))
    (is (some #(= "repeat_blocked" (:kind %)) (:events res))
        "repetir la misma lectura sin cambios intermedios se bloquea")))

(deftest token-budget-stops-the-turn
  (let [store (atom [])
        driver (fn [_]
                 (swap! (llm/usage-sink) conj {:provider :anthropic
                                                     :model "claude-sonnet-5"
                                                     :input 5000 :output 100})
                 {:action "read" :target "own"})
        res (loop/run-agent {:db db :agent-def agent-def :registry (registry store)
                             :driver driver
                             :goal {:criteria [{:name "a" :path ["answer"]
                                                :operator :exists}]}
                             :max-tokens 1000})]
    (is (= :failed (:status res)))
    (is (= :budget-exhausted (:reason res)))
    (is (= :tokens (:budget-kind res)))
    (is (< 0 (get-in res [:usage :cost])))))

(deftest cancel-flag-stops-before-calling-the-driver
  (let [called (atom false)
        res (loop/run-agent {:db db :agent-def agent-def
                             :registry (registry (atom []))
                             :driver (fn [_] (reset! called true)
                                       {:action "verify" :outputs {"answer" 42}})
                             :goal {:criteria []}
                             :cancel-flag (atom true)})]
    (is (= :cancelled (:status res)))
    (is (false? @called))))

(deftest view-compacts-old-events
  (let [seen (atom nil)
        n (atom 0)
        driver (fn [view]
                 (swap! n inc)
                 (when (= 14 @n) (reset! seen view))
                 (if (< @n 14)
                   {:action "read" :target "own"}
                   {:action "verify" :outputs {"answer" 42}}))
        res (loop/run-agent {:db db :agent-def (assoc agent-def :max-steps 20)
                             :registry (registry (atom []))
                             :driver driver
                             :goal {:criteria [{:name "a" :path ["answer"]
                                                :operator :equals :expected 42}]}
                             :context-window 120 :reserve-tokens 100
                             :keep-recent-events 3})]
    (is (= :success (:status res)))
    (is (some #(= "compaction" (:kind %)) (:events @seen))
        "la vista compacta eventos viejos en un resumen")
    (is (some #(= "compaction" (:kind %)) (:events res))
        "la compactacion tambien queda en el trace real")
    (is (<= (count (:events @seen)) 4))))

(deftest budget-exhaustion-returns-the-declared-fallback
  (let [[res _] (run (fn [_] {:action "read" :target "own"})
                     {:agent-def (assoc agent-def :max-steps 2)})]
    (is (= :failed (:status res)))
    (is (= :budget-exhausted (:reason res)))
    (is (= "sin resultado verificado" (:fallback res)))))

(deftest explicit-nil-compaction-options-use-defaults
  ;; bb eval passes :reserve-tokens/:keep-recent-events as nil when a task
  ;; does not set them; the loop must fall back to its defaults, not NPE
  (let [[res _] (run (scripted-driver [{:action "verify" :outputs {"answer" 42}}])
                     {:reserve-tokens nil :keep-recent-events nil :context-window nil})]
    (is (= :success (:status res)))))

(defn- view-documents
  "Every `documents` list the driver saw in its views (string or keyword keys)."
  [views]
  (for [v views
        ev (tree-seq coll? seq v)
        :when (map? ev)
        :let [d (or (:documents ev) (get ev "documents"))]
        :when (sequential? d)]
    d))

(deftest the-view-keeps-every-document-within-the-output-budget
  ;; 53 small propositions (agent.zero's real size after PLAN 20) must all
  ;; reach the driver: the cut is by bytes, not by a fixed count
  (let [views (atom [])
        docs (vec (for [i (range 53)] {:r "legos.onto/uses" :a "agent.zero" :b (str "piece.p" i)}))
        reg (assoc (registry (atom []))
                   "piece.knowledge-read" {:promises #{"knowledge.read"}
                                           :execute (fn [_ _] {:reference "agent.zero" :outcome "unico"
                                                               :documents docs})})
        decisions (atom [{:action "read" :target "own"} {:action "verify" :outputs {"answer" 42}}])
        driver (fn [view] (swap! views conj view) (let [d (first @decisions)] (swap! decisions rest) d))
        res (loop/run-agent {:db db :agent-def agent-def :registry reg :driver driver
                             :goal {:criteria [{:name "answer" :path ["answer"] :operator :equals :expected 42}]}
                             :caller-grants {:read #{"own"} :write #{"own"}}})]
    (is (= :success (:status res)))
    (is (some #(= 53 (count %)) (view-documents @views)))))

(deftest a-turn-past-its-seconds-ends-with-a-result-and-streams-its-events
  ;; live: apos-reflect ran 50 min and was killed from outside, leaving no record;
  ;; max-seconds ends it inside the loop, and :on-event shows each step as it happens
  (let [seen (atom [])
        [res _] (run (fn [_] (Thread/sleep 1100) {:action "read" :target "own"})
                     {:max-seconds 1
                      :ctx {:on-event #(swap! seen conj (:kind %))}})]
    (is (= :failed (:status res)))
    (is (= :time (:budget-kind res)))
    (is (seq @seen) "events reach :on-event while the turn runs")))
