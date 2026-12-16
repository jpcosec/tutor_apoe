(ns legos.lego-encapsulate.core
  "El lego `lego.encapsulate` (PLAN 23): encapsular un proceso es un acto
   reflexivo del agente, no una macro. Lo dispara una NECESIDAD de operar
   sobre el proceso (reusarlo, componerlo, compararlo); el agente describe
   como un todo que hace, que es esencial y que accidental, y por que; esa
   reflexion se CONTRASTA con los records que cito como evidencia y se pone a
   PRUEBA con la prediccion de un caso nuevo, declarada antes de ejecutar.
   Solo si sostiene las tres cosas se escribe la carpeta del lego.

   Orden (nada se escribe hasta el paso 5):
     1 contraste con la evidencia      -> :legos.reflect/contradicted
     2 validacion de puertos y ciclos  -> :legos.compose/port-mismatch|cycle|unknown-piece
     3 prediccion (declarada, luego corrida) -> :legos.reflect/prediction-failed
     4 la reflexion queda registrada SIEMPRE (grafo, contexto legos.reflections,
       y el record del turno): pase o falle
     5 se escribe la carpeta (efectos reversibles), se pinea y se cablea
     6 se valida el lego (L1-L20); si no conforma, se deshace lo escrito
     7 se recarga el registry: el lego es herramienta en el mismo turno

   El rechazo es informacion para el agente: cada hallazgo dice que afirmo y
   con que record choca."
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [legos.compose.interface :as compose]
            [legos.kit.interface :as kit]
            [legos.lego.interface :as lego]
            [legos.lego-encapsulate.contrast :as contrast]
            [legos.lego-encapsulate.render :as render]
            [legos.records.interface :as records]
            [legos.world.interface :as world]))

(def ^:private port-types
  "What a parameter may declare as `type`. `object` and `any` (like no type) mean: take the type from the port the parameter feeds."
  #{"string" "object" "array" "number" "boolean" "any"})
(def ^:private role-capabilities #{"decide" "knowledge.read" "knowledge.write" "goal.verify"})
(def ^:private need-kinds #{"reuse" "compose" "compare"})

(defn- fail! [type msg data] (throw (ex-info msg (assoc data :type type))))

(defn- structured
  "A structured input may arrive as data or as a JSON / EDN string (what an s-expression decision cannot nest)."
  [v]
  (if (string? v)
    (try (json/parse-string v)
         (catch Exception _ (try (edn/read-string v) (catch Exception _ v))))
    v))

(defn- blank? [x] (str/blank? (str x)))

(defn- show-got [v] (let [t (pr-str v)] (if (> (count t) 200) (str (subs t 0 200) "...") t)))

(defn- malformed!
  "Rejects with what is expected and, when given, what arrived: the agent can only
   correct a form it can see."
  ([msg] (fail! :legos.reflect/malformed (str "malformed reflection: " msg) {}))
  ([msg got] (fail! :legos.reflect/malformed (str "malformed reflection: " msg " (got: " (show-got got) ")") {})))

;; --- entradas ---------------------------------------------------------------

(defn- place? [loc]
  (and (map? loc) (not (blank? (get loc "step"))) (or (get loc "input") (get loc "output"))))

(defn parse-inputs
  "The inputs of the lego in string-key form, or `:legos.reflect/malformed` saying what is missing."
  [inputs]
  (let [g (fn [k] (contrast/norm (structured (kit/getk inputs k))))
        need (g "need") evidence (g "evidence") abs (g "abstraction") pred (g "prediction")
        id (str (kit/getk inputs "id")) capability (str (kit/getk inputs "capability"))
        evidence (cond (string? evidence) [evidence] :else evidence)
        conditions (let [c (when (map? abs) (get abs "conditions"))]
                     (cond (map? c) {"holds" (vec (get c "holds")) "does_not_hold" (vec (get c "does_not_hold"))}
                           (sequential? c) {"holds" [] "does_not_hold" (vec c)}
                           :else {"holds" [] "does_not_hold" []}))
        ;; the LLM may send any JSON here: a non-map abstraction is malformed, not a crash
        abs (if (map? abs) (assoc abs "conditions" conditions) abs)]
    (when-not (re-matches #"[a-z][a-z0-9-]*" id) (malformed! "`id` must be lowercase words joined by hyphens, e.g. fetch-and-quote" id))
    (when-not (re-matches #"[a-z][a-z0-9.-]*" capability) (malformed! "`capability` must look like `web.quote`" capability))
    (when (role-capabilities capability) (malformed! (str "capability " capability " is a role of the loop; choose another")))
    (when-not (and (map? need) (need-kinds (get need "kind")) (not (blank? (get need "task"))))
      (malformed! "`need` is {kind: reuse|compose|compare, task: <the concrete task that requires operating on the process>}; without a need there is no encapsulation" (kit/getk inputs "need")))
    (when-not (and (sequential? evidence) (>= (count (distinct evidence)) 2) (every? string? evidence))
      (malformed! "`evidence` must cite at least two different records (execution ids) where you ran the process" evidence))
    (when-not (and (map? abs) (not (blank? (get abs "purpose")))) (malformed! "`abstraction.purpose` is empty: say what the process does as a whole"))
    (let [steps (get abs "steps")]
      (when-not (and (sequential? steps) (seq steps)
                     (every? #(and (map? %) (not (blank? (get % "step"))) (not (blank? (get % "piece"))) (not (blank? (get % "why"))))
                             steps))
        (malformed! "`abstraction.steps` needs, for every step: step, piece and why (what it contributes to the whole)"))
      (when-not (apply distinct? (map #(get % "step") steps)) (malformed! "step ids must be distinct")))
    (when-not (every? #(and (map? %) (re-matches #"[a-z][a-z0-9_-]*" (str (get % "name"))) (or (nil? (get % "type")) (port-types (get % "type"))) (not (blank? (get % "why"))))
                      (get abs "parameters"))
      (malformed! "every parameter needs name (lowercase), why it is a parameter and, optionally, a primitive type (string|array|number|boolean); without one its type is the type of the port it feeds"))
    (when-not (every? #(and (map? %) (not (blank? (get % "what"))) (not (blank? (get % "why")))
                            (place? (get % "at"))
                            (or (nil? (get % "same_as")) (place? (get % "same_as"))))
                      (get abs "invariants"))
      (malformed! "every invariant needs what, why and `at` ({step, input|output}: where it can be checked against the evidence); optionally `same_as` (another {step, input|output}) when what does not change is a relation between the two" (get abs "invariants")))
    (when (empty? (get conditions "does_not_hold"))
      (malformed! "`abstraction.conditions` must say when the process does NOT hold (does_not_hold)" (get abs "conditions")))
    (when-not (and (map? (get abs "result")) (seq (get abs "result")))
      (malformed! "`abstraction.result` maps each output name to {step, port} (or {input}), e.g. (result (text (step \"s2\") (port \"text\")))" (get abs "result")))
    (when-not (and (map? pred) (map? (get pred "inputs")) (map? (get pred "expect")) (seq (get pred "expect")))
      (malformed! "`prediction` is {inputs: <a NEW case>, expect: <port -> expected value>}, declared before running" pred))
    {:id id :capability capability :need need :evidence (vec evidence) :abstraction abs :prediction pred}))

;; --- registro de la reflexion ----------------------------------------------

(defn- session? [ctx] (kit/session? ctx))

(defn- register!
  "Leaves the reflection in the graph as persisted declarations (context `legos.reflections`, Kimun `assert!`, K5), grouped by the execution: they survive `reload!`, git versions them and `effect.undo` of the turn reverts them. Best effort, never masks the outcome. Returns nil."
  [env rid {:keys [id need evidence prediction status data]}]
  (when (session? env)
    (doseq [[r b] (concat [["reflection-of" (str "piece." id)]
                           ["reflection-need" (pr-str need)]
                           ["reflection-prediction" (pr-str prediction)]
                           ["reflection-status" (name status)]
                           ["reflection-edn" (pr-str (assoc data :status status))]]
                          (for [e evidence] ["reflection-evidence" e]))]
      (try (kit/assert-knowledge! env "piece.lego-encapsulate" "reflection"
                                  {:r (str "legos.onto/" r) :a rid :b b} "legos.reflections")
           (catch Exception _ nil))))
  nil)

;; --- piezas y contratos ------------------------------------------------------

(defn- root-of [env]
  (str (fs/real-path (fs/absolutize (or (:root env) (when (:world env) (world/project-root (:world env))) ".")))))

(defn- registry-of [ctx] (let [r (:registry ctx)] (if (instance? clojure.lang.IDeref r) @r r)))

(defn- ->spec
  "The composition spec (keyword form `compose` runs) of the abstraction, with its inputs from the parameters and its outputs typed from the result ports."
  [abstraction reg]
  (let [steps (get abstraction "steps")
        src (fn [s] (if (contains? s "input") {:input (get s "input")} {:step (get s "step") :port (get s "port")}))
        spec-steps (vec (for [st steps]
                          (cond-> {:step (get st "step") :piece (get st "piece") :why (get st "why")
                                   :bindings (into {} (for [[p s] (get st "bindings")] [p (src s)]))}
                            (seq (get st "inputs")) (assoc :inputs (get st "inputs")))))
        feeds (fn [pname]
                ;; the type of the first input port the parameter is bound to
                (first (for [st spec-steps
                             [p src] (:bindings st)
                             :when (= pname (:input src))
                             :let [piece (get reg (:piece st))
                                   port (first (filter #(= p (:name %)) (:inputs piece)))]
                             :when (:type port)]
                         (:type port))))
        inputs (vec (for [{:strs [name type why]} (get abstraction "parameters")
                          :let [declared (when-not (#{"object" "any"} type) type)
                                t (or declared (feeds name))]]
                      (cond-> {:name name :type (or t "any")}
                        (nil? t) (assoc :why (str "the parameter feeds no typed port; " why)))))
        type-of (fn [s] (if (contains? s "input")
                          (:type (first (filter #(= (get s "input") (:name %)) inputs)))
                          (let [piece (get reg (:piece (first (filter #(= (get s "step") (:step %)) spec-steps))))]
                            (:type (first (filter #(= (get s "port") (:name %)) (:outputs piece)))))))
        result (get abstraction "result")]
    {:inputs inputs
     :outputs (vec (for [[o s] result
                         :let [t (type-of s)]]
                     (cond-> {:name o :type (or t "any")}
                       (nil? t) (assoc :why "the step that produces it declares no type for it"))))
     :steps spec-steps
     :result (into {} (for [[o s] result] [o (src s)]))}))

(defn- union-effects [spec reg]
  (let [es (set (mapcat #(:effects (get reg (:piece %))) (:steps spec)))
        es (disj es "none")]
    (if (seq es) es #{"none"})))

(defn- validate-spec! [id spec reg]
  (compose/validate-composition (str "piece." id) spec
                                (fn [pid] (when-let [e (get reg pid)] {:inputs (:inputs e) :outputs (:outputs e)}))
                                (fn [pid] (:composition (get reg pid)))))

;; --- evidencia -------------------------------------------------------------

(defn- records-dir [ctx]
  (let [d (or (:records-dir ctx) (get-in ctx [:fork-opts :records-dir]) "runs/records")]
    (if (fs/absolute? (str d)) (str d) (str (fs/path (root-of ctx) d)))))

(defn- load-runs [ctx evidence]
  (let [dir (records-dir ctx)]
    (vec (for [rid evidence]
           (let [r (records/load-record dir rid)]
             (when-not r (malformed! (str "no record " rid " under " dir ": cite the execution id of a past turn")))
             {:record rid :run (contrast/run-of r)})))))

;; --- prediccion ------------------------------------------------------------

(defn- check-prediction-is-new! [abstraction pred cases]
  (let [names (set (map #(get % "name") (get abstraction "parameters")))
        given (get pred "inputs")]
    (when-not (= names (set (keys given)))
      (malformed! (str "the prediction's inputs must give exactly the parameters " (pr-str (sort names)))))
    (when (some #(= given (:inputs %)) cases)
      (fail! :legos.reflect/malformed
             "malformed reflection: the predicted case is one of the evidence cases; predict a NEW case (reproducing what you saw proves nothing)"
             {}))))

(defn- run-case
  "Runs the composition `spec` over `inputs`: `{:ok outputs}` or `{:error msg}`."
  [spec reg ctx id inputs]
  (try {:ok (compose/run-composition spec (fn [p] (get reg p)) ctx inputs (str "piece." id))}
       (catch clojure.lang.ExceptionInfo e {:error (ex-message e)})))

;; --- escritura -------------------------------------------------------------

(defn- since [env start] (vec (drop start @(:activity-sink env))))

(defn- rollback!
  "Reverts (Kimun `revert!`) the activities this encapsulation wrote; best effort."
  [env acts]
  (when (seq acts)
    (try (world/revert! (:world env) (mapv :id acts) {:actor "piece.lego-encapsulate" :reason "rollback of a rejected encapsulation"})
         (catch Exception _ nil)))
  (try (world/reload! (:world env)) (catch Exception _ nil)))

(defn- write-folder!
  "Writes the folder of the lego, its lock entry and the `uses` of the agent. Returns the written relative paths."
  [env {:keys [id spec abstraction need evidence prediction contrast outcome capability agent-id cases]}]
  (let [root (root-of env)
        dir (str "legos/compositions/" id)
        decl (render/declaration {:id id :capability capability :inputs (:inputs spec) :outputs (:outputs spec)
                                  :effects (:effects spec)})
        sha (render/sha256-of-text decl)
        conds (get abstraction "conditions")
        files [[(str dir "/" id ".clj") decl]
               [(str dir "/pkg.edn") (render/pkg-edn id sha)]
               [(str dir "/piece." id ".self.md")
                (render/self-doc {:id id :purpose (get abstraction "purpose") :parameters (get abstraction "parameters")
                                  :steps (get abstraction "steps")
                                  :does-not (mapv #(str "No vale cuando: " %) (get conds "does_not_hold"))})]
               [(str dir "/steps.edn") (render/steps-edn spec)]
               [(str dir "/cases.edn") (render/cases-edn cases)]
               [(str dir "/reflection.md")
                (render/reflection-md {:id id :need need :abstraction abstraction :evidence evidence
                                       :contrast contrast :prediction prediction :outcome outcome})]]
        read-text (fn [rel] (slurp (str (fs/path root rel))))
        write! (fn [rel content] (kit/write-file! env "piece.lego-encapsulate" (str "encapsulate " id) rel content))]
    (doseq [[rel content] files] (write! rel content))
    (write! "kimun.lock.edn" (render/lock-with (read-text "kimun.lock.edn") id sha))
    (write! "kimun/agents.clj" (render/agents-with (read-text "kimun/agents.clj") agent-id id))
    (conj (mapv first files) "kimun.lock.edn" "kimun/agents.clj")))

(defn- own-findings
  "Findings of `validate-graph` about the new lego (its piece, its folder or its `uses`)."
  [world id]
  (let [pid (str "piece." id)
        mine? (fn [{:keys [focus target message]}]
                (or (= focus pid) (= focus id) (= target pid) (str/ends-with? (str focus) pid)
                    (str/includes? (str message) pid)))]
    ;; no fallback: without the semantic engine the shape cannot be checked, so the
    ;; caller rejects and rolls back (same contract as lego_contract_test)
    (vec (filter mine? (:findings (lego/validate-graph world))))))

;; --- el lego -----------------------------------------------------------------

(defn execute
  "Encapsulates a process the agent reflected on (see ns doc). Raises, never
   writing anything but the reflection itself, when the reflection is
   malformed, contradicted by its evidence, its ports do not fit, or its
   prediction fails; otherwise writes the lego folder and returns
   `{\"status\" \"accepted\" \"piece\" id \"reflection\" id \"files\" [...] ...}`."
  [ctx inputs]
  (let [env (assoc ctx :piece-id "piece.lego-encapsulate")
        rid-of (fn [id] (str "refl-" id "-" (System/currentTimeMillis)))
        parsed (try (parse-inputs inputs)
                    (catch clojure.lang.ExceptionInfo e
                      (register! env (rid-of "unparsed")
                                 {:id "unparsed" :need (kit/getk inputs "need") :evidence [] :prediction (kit/getk inputs "prediction")
                                  :status :malformed :data {:message (ex-message e)}})
                      (throw e)))
        {:keys [id capability need evidence abstraction prediction]} parsed
        rid (rid-of id)
        reg (registry-of ctx)
        reflected (fn [status data]
                    (register! env rid {:id id :need need :evidence evidence :prediction prediction
                                        :status status :data (assoc data :abstraction abstraction :capability capability)}))
        reject! (fn [status type msg data]
                  (reflected status (assoc data :message msg))
                  (fail! type (str msg "\n(reflection " rid " is registered: read it back in the graph or in this turn's record)")
                         (assoc data :reflection {:id rid :status status :abstraction abstraction :need need :evidence evidence
                                                  :prediction prediction :message msg})))]
    ;; a lego exists when it is declared; effect.undo leaves its folder empty (git does not track
    ;; empty directories, L19 ignores them), and that must not block encapsulating the id again
    (when (or (contains? reg (str "piece." id))
              (fs/exists? (fs/path (root-of env) "legos" "compositions" id (str id ".clj"))))
      (reject! :malformed :legos.reflect/malformed (str "piece." id " already exists; choose another id") {}))
    ;; 1. contraste con la evidencia
    (let [runs (try (load-runs env evidence)
                    (catch clojure.lang.ExceptionInfo e (reject! :malformed (:type (ex-data e)) (ex-message e) {})))
          {:keys [findings checks cases]} (contrast/contrast abstraction runs)]
      (when (seq findings)
        (reject! :contradicted :legos.reflect/contradicted (contrast/explain findings) {:findings findings}))
      ;; 2. el proceso como lego: puertos y ciclos
      (let [spec (->spec abstraction reg)
            _ (try (validate-spec! id spec reg)
                   (catch clojure.lang.ExceptionInfo e
                     (reject! :port-mismatch (:type (ex-data e)) (ex-message e) {})))
            spec (assoc spec :effects (union-effects spec reg))
            _ (try (check-prediction-is-new! abstraction prediction cases)
                   (catch clojure.lang.ExceptionInfo e (reject! :malformed (:type (ex-data e)) (ex-message e) {})))
            ;; 3. la prediccion se declara (queda registrada) ANTES de correrla
            _ (reflected :declared {:checks checks})
            ran (run-case spec reg env id (get prediction "inputs"))
            gaps (if (:ok ran)
                   (contrast/expectation-gaps (get prediction "expect") (:ok ran))
                   [{:port "*" :expected (get prediction "expect") :got (:error ran)}])]
        (when (seq gaps)
          (reject! :prediction-failed :legos.reflect/prediction-failed
                   (str "the prediction failed, so the process is not understood yet: "
                        (str/join "; " (for [{:keys [port expected got]} gaps]
                                         (str "port '" port "' expected " (pr-str expected) " but got " (pr-str got))))
                        ". Nothing was encapsulated. Reflect again on what the process really does (what is essential, what is accidental) and predict again.")
                   {:gaps gaps :predicted prediction :got (:ok ran)}))
        ;; 5. se escribe la carpeta
        (let [start (count @(:activity-sink env))
              outcome {:status "accepted" :got (:ok ran)}
              all-cases (conj (vec (for [c cases] (assoc c :source (:source c))))
                              {:source "prediction" :inputs (get prediction "inputs") :expect (:ok ran)})
              written (try (write-folder! env {:id id :spec spec :abstraction abstraction :need need :evidence evidence
                                               :prediction prediction :contrast {:checks checks} :outcome outcome
                                               :capability capability :agent-id (or (:agent-id ctx) "agent.zero")
                                               :cases all-cases})
                           (catch Throwable t
                             (rollback! env (since env start))
                             (reject! :shape-invalid :legos.reflect/shape-invalid
                                      (str "could not write the lego: " (ex-message t)) {})))
              ;; 6. se valida el lego; si no conforma, se deshace
              bad (try (own-findings (:world env) id)
                       (catch Throwable t [{:rule "?" :message (str "validation failed: " (ex-message t))}]))]
          (when (seq bad)
            (rollback! env (since env start))
            (reject! :shape-invalid :legos.reflect/shape-invalid
                     (str "the encapsulated lego does not conform; everything written was undone: "
                          (str/join "; " (map :message bad)))
                     {:findings bad}))
          ;; 7. el registry sigue al grafo: el lego es herramienta en este turno
          (when-let [reload (:reload-registry! ctx)] (reload))
          (let [effects (mapv :id (since env start))]
            (reflected :accepted {:checks checks :cases (count all-cases) :piece (str "piece." id)})
            {"status" "accepted"
             "piece" (str "piece." id)
             "reflection" rid
             "files" written
             "execution" (:execution-id ctx)
             "effects" effects
             "contrast" {"checks" checks "records" evidence}}))))))

(defn run-cases
  "Runs the cases of composed lego `piece-id` (`cases.edn`) against the live registry of `ctx`:
   `{:ok bool :results [{:inputs :ok? :gaps}]}`. This is the completion test `cases:<id>`."
  [ctx piece-id]
  (let [reg (registry-of ctx)
        entry (get reg piece-id)
        id (str/replace piece-id #"^piece\." "")
        cases (:cases (edn/read-string (slurp (str (fs/path (root-of ctx) "legos" "compositions" id "cases.edn")))))
        results (vec (for [{:keys [inputs expect]} cases
                           :let [ran (try {:ok ((:execute entry) ctx inputs)}
                                          (catch clojure.lang.ExceptionInfo e {:error (ex-message e)}))
                                 gaps (if (:ok ran) (contrast/expectation-gaps (contrast/norm expect) (contrast/norm (:ok ran)))
                                          [{:port "*" :got (:error ran)}])]]
                       {:inputs inputs :ok? (empty? gaps) :gaps gaps}))]
    {:ok (and (seq results) (every? :ok? results)) :results results}))
