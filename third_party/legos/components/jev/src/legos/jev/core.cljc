(ns legos.jev.core
  "El gate Jev: juicio acotado (System One) entre que `decide` propone una
   accion y que se ejecuta. Define la politica, la
   pregunta y el resultado de Jev.

   Jev nunca concede permisos ni inventa targets: en modo `:choice` solo
   elige entre las alternativas que el autor de la KB ya declaro
   (`option-id -> target autorizado`). Bajo el umbral de confianza (o de
   score) la escalada es `:reject` —falla cerrado, no muta nada.

   El driver real es el servicio TypeSafe (`api.typesafe.ai/v1/systemone`,
   via `make-typesafe-jev-fn`); `legos.drivers/make-jev-driver` queda como
   driver alternativo sobre un LLM generico."
  (:require [cheshire.core :as json]
            [legos.llm.interface :as llm]))

(declare make-typesafe-jev-fn)

(def default-policy
  "Default Jev gate wired by turn/chat when a TypeSafe key is configured:
   judges `act`/`write` decisions (never reads/verifies) against the
   proposed decision itself —ports exactly as declared, target declared
   and authorized, proposition over a declared relation. Choice is
   between the closed alternatives `authorized`/`none`; the gate only
   thresholds confidence, it never grants the target."
  {:id "legos.jev.default"
   :type :choice
   :question (str "Given the proposed decision, is it correctly formed and authorized? "
                  "Choose authorized only if: act targets a declared callable tool with exactly "
                  "its declared input ports (no invented port names), or write asserts a "
                  "proposition over a declared relation within the agent scopes. "
                  "Otherwise choose none.")
   :applies-to ["act" "write"]
   :min-confidence 0.5
   :alternatives {"authorized" "ok" "none" "not-ok"}})

(defn default-jev
  "`{:policy :jev-fn}` for the default gate when a TypeSafe key is
   configured (`:api-key` opt, else env), or nil —callers then run without
   Jev instead of failing. `:transport` injectable for tests."
  ([] (default-jev {}))
  ([opts]
   (try
     (let [f (make-typesafe-jev-fn opts)]
       {:policy default-policy :jev-fn f})
     (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) _ nil))))

(defn- term-name [node] (when (map? node) (:term node)))

(defn policy-from-graph
  "Materializes a JevPolicy from graph propositions about `policy-id`:
   `legos.onto/jev-question`, `jev-min-confidence`, `gates` (applies-to),
   `jev-option` + `jev-option-target` (alternatives). Returns nil when the
   policy declares no question."
  [db policy-id]
  (let [props (filter #(= policy-id (term-name (:a %))) (:propositions db))
        by-rel (fn [suffix] (filter #(clojure.string/ends-with? (str (:r %)) suffix) props))
        question (some-> (first (by-rel "/jev-question")) :b str)
        option-target (into {}
                            (for [{:keys [r a b]} (:propositions db)
                                  :when (clojure.string/ends-with? (str r) "/jev-option-target")]
                              [(term-name a) (term-name b)]))]
    (when (and question (not (clojure.string/blank? question)))
      {:id policy-id
       :type :choice
       :question question
       :applies-to (mapv :b (by-rel "/gates"))
       :min-confidence (let [v (-> (first (by-rel "/jev-min-confidence")) :b)]
                         (cond (number? v) (double v)
                               (string? v) (try (Double/parseDouble v) (catch #?(:clj Exception :cljs js/Error) _ 0))
                               :else 0))
       :alternatives (into {}
                           (for [{:keys [b]} (by-rel "/jev-option")]
                             (let [opt (term-name b)]
                               ;; option terms are named option.<id>; the choice id is the suffix
                               [(if (clojure.string/starts-with? opt "option.")
                                  (subs opt (count "option."))
                                  opt)
                                (get option-target opt opt)])))})))

(defn policy-for-agent
  "The declared Jev policy of `agent-id` by naming convention
   (`agent.zero.jev` -> `policy.agent-zero-jev`), or nil."
  [db agent-id]
  (policy-from-graph db (str "policy." (clojure.string/replace (str agent-id) "." "-"))))

(defn gated-action?
  "True when `policy` gates decision `action` (name membership in `:applies-to`)."
  [policy action]
  (boolean (some #(= action %) (:applies-to policy))))

(defn- rejected!
  "Raises `ex-info` `:legos.jev/rejected` with `data`."
  [msg data]
  (throw (ex-info msg (assoc data :type :legos.jev/rejected))))

(defn check-result
  "Checks one JevResult map `{:accepted :certainty :score}` against `policy`.
   Returns the result when it clears `:min-confidence` (and `:min-score` for
   `:score` policies); raises `:legos.jev/rejected` otherwise —including when
   the result itself says not accepted. The computation of the result (the
   LLM call) is the caller's driver; this is the gate contract."
  [policy {:keys [accepted certainty score] :as result}]
  (when-not accepted
    (rejected! "Jev result was not accepted" {:policy (:id policy) :result result
                                               :choice (:choice result) :certainty certainty}))
  (when (< (double (or certainty 0)) (double (:min-confidence policy 0)))
    (rejected! "below Jev min-confidence" {:policy (:id policy) :result result
                                           :choice (:choice result) :certainty certainty}))
  (when (and (= :score (:type policy)) (some? score)
             (< (double score) (double (:min-score policy 0))))
    (rejected! "below Jev min-score" {:policy (:id policy) :result result
                                       :choice (:choice result) :certainty certainty}))
  result)

(defn gate
  "Runs `jev-fn` (the bounded-decision driver: policy+decision+ctx ->
   JevResult) only when `policy` gates `decision`'s action, checks its
   result, and returns the decision. `ctx` carries the authoritative
   context the judgment needs (declared tool contracts, scopes, agent) —
   without it a remote Jev cannot tell a correct act from an invented
   one and (correctly) refuses. Ungated decisions pass through untouched;
   gated ones that fail Jev raise `:legos.jev/rejected` before anything
   mutates."
  ([policy decision jev-fn] (gate policy decision jev-fn nil))
  ([policy decision jev-fn ctx]
   (if (gated-action? policy (:action decision))
     (do (check-result policy (jev-fn policy decision ctx))
         decision)
     decision)))

;; --- driver TypeSafe ---

(def default-transport
  "POSTs with the shared retry/timeout transport (`legos.llm`)."
  (llm/make-http-transport {}))

(defn- distribution-keys?
  "True when `probabilities` (string-keyed map) covers exactly `expected` keys."
  [probabilities expected]
  (= (set expected) (set (keys (or probabilities {})))))

(defn make-typesafe-jev-fn
  "Builds a `(fn [policy decision] JevResult)` over the TypeSafe SystemOne
   API (`POST /v1/systemone`, model `jev-latest` by default): the typed question carries the policy's criteria
   (alternatives map / rubric list / noul criteria), and the answer is
   validated against them —choice inside the declared set with a matching
   probability distribution, score within the rubric with matching
   distribution keys, noul a probability in [0,1]. Any mismatch answers
   `:accepted false` (fail closed at `check-result`), HTTP failures throw
   `:legos.jev/transport`. `:api-key` defaults to `TYPESAFE_API_KEY` or
   `TYPESAFE_KEY` from the environment; `:transport` is injectable."
  ([ ] (make-typesafe-jev-fn {}))
  ([{:keys [api-key model endpoint transport]
     :or {model "jev-latest"
          endpoint "https://api.typesafe.ai/v1/systemone"
          transport default-transport}}]
   (let [key (or api-key (System/getenv "TYPESAFE_API_KEY") (System/getenv "TYPESAFE_KEY"))]
     (when (or (nil? key) (clojure.string/blank? (str key)))
       (throw (ex-info "TYPESAFE_API_KEY is not set" {:type :legos.jev/missing-config})))
     (fn [policy decision & [ctx]]
       (let [type (name (:type policy))
             criteria (case type
                        "choice" (into {} (:alternatives policy))
                        "score" (vec (:rubric policy))
                        "noul" (or (:criteria policy) {"true" "yes" "false" "no"}))
             payload {:model model
                      :state {:decision decision :context ctx}
                      :questions {:decision (cond-> {:type type
                                                      :instructions (str (:question policy))}
                                                (some? criteria) (assoc :criteria criteria))}}
             res (transport {:url endpoint
                             :headers {"Authorization" (str "Bearer " key)
                                       "Content-Type" "application/json"}
                             :body (json/generate-string payload)})
             body (try (json/parse-string (str (:body res)))
                       (catch #?(:clj Exception :cljs js/Error) _ nil))
             answer (get-in body ["answers" "decision"])
             resp-model (get body "model" model)]
         (when-not (= 200 (:status res))
           (throw (ex-info (str "Jev returned HTTP " (:status res))
                           {:type :legos.jev/transport :status (:status res)})))
         (when-not (map? answer)
           (throw (ex-info "Invalid Jev response: missing answers.decision"
                           {:type :legos.jev/transport})))
         (let [confidence (double (or (get answer "confidence") 0))
               base {:type type :model resp-model :probabilities (get answer "probabilities")}]
           (case type
             "choice" (let [choice (get answer "choice")
                            probs (get answer "probabilities")]
                        (if (and (contains? criteria choice)
                                 (distribution-keys? probs (keys criteria)))
                          ;; certainty = probabilidad de la opcion elegida (no el confidence
                          ;; autorreportado, que TypeSafe no siempre calibra contra la distribucion)
                          (assoc base :choice choice :confidence confidence
                                 :certainty (double (or (get probs choice) confidence))
                                 :accepted true)
                          (assoc base :accepted false :certainty 0)))
             "score" (let [score (get answer "score")
                           levels (count criteria)]
                       (if (and (number? score) (<= 0 score) (< score levels)
                                (distribution-keys? (get answer "probabilities")
                                                    (map str (range levels))))
                         (assoc base :score score :confidence confidence
                                :certainty confidence :accepted true)
                         (assoc base :accepted false :certainty 0)))
             "noul" (let [v (get answer "noul")]
                      (if (and (number? v) (<= 0 v 1))
                        (assoc base :noul (double v) :confidence confidence
                               :certainty (max confidence (double v)) :accepted true)
                        (assoc base :accepted false :certainty 0)))
             (assoc base :accepted false :certainty 0))))))))
