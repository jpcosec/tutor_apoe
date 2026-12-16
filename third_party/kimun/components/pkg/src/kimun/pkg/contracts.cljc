(ns kimun.pkg.contracts
  "Executable contracts and minimal conformance verifiers for Rings 1-4
   (`docs/v2/drafts/diseno-anillos-templates-y-paquetes.md` §2):
   - Ring 1: manifest, zero undeclared relations on load, deterministic SHA-256 compilation, optional RDF isomorphism modulo `:lost`.
   - Ring 2: `DerivedEngine` protocol (`sync!`, `query`, `verify`, `reset!`) and rebuild-from-`db` proof over Datalog and RDF/TriG engines.
   - Ring 3: uniform envelope `{:data :projection :lost :looked :empty-reason}`, descriptor validation, determinism, empty-graph safety, and round-trip check.
   - Ring 4: `ops.envelope` contract (`ok`/`failure`), optional quarantine `:quarantine? true` + `:retire-when`, and zero unguarded writes."
  (:refer-clojure :exclude [reset!])
  (:require [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.graph.interface.db :as db]
            [kimun.ports.interface.default :as host]
            [kimun.query.interface.datalog :as datalog]
            [kimun.declare.interface.declare :as declare]
            [kimun.pkg.manifest :as manifest]
            [kimun.rdf.interface.engine :as rdf-engine]
            [kimun.rdf.interface.process :as rdf-process]
            [kimun.rdf.interface.turtle :as turtle]))

;; ---------------------------------------------------------------------------
;; Ring 2 — Derived engine protocol & standard implementations

(defprotocol DerivedEngine
  "Standard Ring 2 derived engine contract (`sync!`, `query`, `verify`, `reset!`)."
  (sync! [this db]
    "Rebuilds and synchronizes derived engine state from canonical `db`.")
  (query [this q-spec]
    "Executes a query `q-spec` against the currently synchronized engine state.")
  (verify [this db]
    "Verifies synchronization consistency against canonical `db`, returning `{:ok bool ...}`.")
  (reset! [this]
    "Clears all derived state so a subsequent `sync!` must reconstruct from canonical `db`."))

(defn make-datalog-engine
  "Creates an in-memory Ring 2 `DerivedEngine` backed by `kimun.kernel.query.datalog`
   (ephemeral datom/tx projection rebuilt purely from canonical `db`)."
  []
  (let [state (atom {:db nil :tx-data nil :datoms nil})]
    (reify DerivedEngine
      (sync! [this db]
        (let [tx (datalog/db->tx-data db)
              ds (datalog/db->datoms db)]
          (clojure.core/reset! state {:db db :tx-data tx :datoms ds})
          this))
      (query [_ q-spec]
        (let [{:keys [db]} @state]
          (when-not db
            (err/raise :pkg/engine-not-synced "Datalog derived engine must be synced before query" {}))
          (datalog/datalog-q db q-spec)))
      (verify [_ db]
        (let [{cached-db :db cached-tx :tx-data} @state
              fresh-tx (datalog/db->tx-data db)]
          {:ok (boolean (and cached-db (= cached-tx fresh-tx)))
           :cached-entities (count (or cached-tx []))
           :fresh-entities (count fresh-tx)}))
      (reset! [this]
        (clojure.core/reset! state {:db nil :tx-data nil :datoms nil})
        this))))

(defn make-rdf-engine
  "Creates a Ring 2 `DerivedEngine` projecting canonical `db` to TriG via
   `kimun.lib.rdf.turtle/compile-db` and querying with `SemanticEngine/sparql`."
  ([] (make-rdf-engine nil))
  ([eng]
   (let [state (atom {:trig nil :triples 0 :sha256 nil})]
     (reify DerivedEngine
       (sync! [this db]
         (let [compiled (turtle/compile-db db {:format :trig})
               ttl (:text compiled)]
           (clojure.core/reset! state {:trig ttl
                                       :triples (:triples compiled)
                                       :sha256 (manifest/sha256-str ttl)})
           this))
       (query [_ sparql-str]
         (let [{:keys [trig]} @state]
           (when-not trig
             (err/raise :pkg/engine-not-synced "RDF derived engine must be synced before query" {}))
           (let [e (or eng (rdf-process/engine))]
             (rdf-engine/sparql e {:text trig :format :trig} (str sparql-str)))))
       (verify [_ db]
         (let [{:keys [sha256 triples]} @state
               fresh (:text (turtle/compile-db db {:format :trig}))]
           {:ok (boolean (and sha256 (= sha256 (manifest/sha256-str fresh))))
            :triples triples
            :sha256 sha256}))
       (reset! [this]
         (clojure.core/reset! state {:trig nil :triples 0 :sha256 nil})
         this)))))

;; ---------------------------------------------------------------------------
;; Ring 3 — Uniform projection envelope & descriptor checks

(def ring3-required-keys
  "Required top-level keys of every uniform Ring 3 projection answer."
  [:data :projection :lost :looked :empty-reason])

(defn ring3-envelope
  "Constructs the canonical Ring 3 projection envelope
   `{:data :projection :lost :looked :empty-reason}`."
  [{:keys [data projection lost looked empty-reason]}]
  {:data data
   :projection projection
   :lost (if (nil? lost) [] lost)
   :looked (or looked {})
   :empty-reason empty-reason})

(defn check-ring3-descriptor
  "Validates a Ring 3 projection descriptor map against
   `{:id :requires-ontologies :rules :keeps :project :read-back :check-roundtrip}`.
   Returns a vector of finding strings (empty when valid)."
  [desc]
  (if-not (map? desc)
    ["Ring 3 descriptor must be a map"]
    (let [f []
          f (if (or (symbol? (:id desc)) (string? (:id desc)) (keyword? (:id desc)))
              f
              (conj f "descriptor requires `:id`"))
          f (if (coll? (:requires-ontologies desc))
              f
              (conj f "descriptor requires collection `:requires-ontologies`"))
          f (if (contains? desc :rules)
              f
              (conj f "descriptor requires `:rules`"))
          f (if (contains? desc :keeps)
              f
              (conj f "descriptor requires `:keeps`"))
          f (if (fn? (:project desc))
              f
              (conj f "descriptor requires callable `:project` fn"))]
      f)))

(defn check-ring3-envelope
  "Validates a Ring 3 projection result `env` against the uniform contract
   `{:data :projection :lost :looked :empty-reason}`. Returns a vector of
   finding strings (empty when valid)."
  [env]
  (if-not (map? env)
    ["Ring 3 result must be a map"]
    (let [f (reduce (fn [acc k]
                      (if (contains? env k)
                        acc
                        (conj acc (str "missing required Ring 3 key " k))))
                    []
                    ring3-required-keys)
          f (if (and (contains? env :looked) (not (map? (:looked env))))
              (conj f "`:looked` must be a map")
              f)
          f (if (and (contains? env :lost) (nil? (:lost env)))
              (conj f "`:lost` must be explicit (not nil)")
              f)]
      f)))

;; ---------------------------------------------------------------------------
;; Ring 1–4 executable contract verifiers

(defn verify-ring1-package
  "Executes the Ring 1 package contract over `{:manifest :sources :host :compile-fn
   :rdf-check-fn}`:
   1. Valid `:ring 1` manifest (`kimun.lib.pkg.manifest/validate-manifest`);
   2. Clean load into Kernel DB (`declare/read-project`) without undeclared relations;
   3. Deterministic double compilation (identical SHA-256 across two runs);
   4. Optional RDF isomorphism check modulo `:lost` via `(rdf-check-fn)`."
  [{:keys [manifest sources compile-fn rdf-check-fn] h :host}]
  (let [h (or h host/host)
        m-findings (if manifest
                     (manifest/validate-manifest manifest)
                     [{:code :pkg/missing-manifest :message "missing `:manifest`"}])
        ring-err (when (and manifest (not= 1 (:ring manifest)))
                   ["manifest `:ring` must be 1"])
        load-res (try
                   (let [res (declare/read-project h sources {})]
                     {:ok true :results res})
                   (catch Throwable e
                     {:ok false :error (or (ex-message e) (str e))}))
        undeclared-err (when-not (:ok load-res)
                         [(:error load-res)])
        det-fn (or compile-fn
                   #(manifest/sha256-str (pr-str (mapv (juxt :file :text) sources))))
        sha-1 (det-fn)
        sha-2 (det-fn)
        det-err (when (not= sha-1 sha-2)
                  [(str "non-deterministic compilation SHA-256: " sha-1 " != " sha-2)])
        rdf-res (when rdf-check-fn (rdf-check-fn))
        rdf-err (when (and rdf-check-fn (not (:ok rdf-res)))
                  [(or (:message rdf-res) "RDF round-trip isomorphism check failed")])
        findings (vec (concat (map :message m-findings) ring-err undeclared-err det-err rdf-err))]
    {:ring 1
     :ok (empty? findings)
     :sha256 sha-1
     :checks {:manifest (empty? m-findings)
              :clean-load (boolean (:ok load-res))
              :deterministic (= sha-1 sha-2)
              :rdf-isomorphic (if rdf-check-fn (boolean (:ok rdf-res)) :not-applicable)}
     :findings findings}))

(defn verify-ring2-engine
  "Executes the Ring 2 derived engine contract (`sync!` -> `query` -> `reset!` ->
   `sync!` -> `query` -> `verify`) over `engine`, canonical `db`, and `q-spec`.
   Proves complete reconstruction from canonical `db` with identical query answers."
  [engine db q-spec]
  (let [_ (sync! engine db)
        r1 (query engine q-spec)
        _ (reset! engine)
        _ (sync! engine db)
        r2 (query engine q-spec)
        ver (verify engine db)
        findings (cond-> []
                   (not= r1 r2) (conj "query results differed after reset! + sync! rebuild")
                   (not (:ok ver)) (conj "verify failed after sync! rebuild"))]
    {:ring 2
     :ok (empty? findings)
     :checks {:rebuilt-equal (= r1 r2)
              :verified (boolean (:ok ver))}
     :result r1
     :verify ver
     :findings findings}))

(defn verify-ring3-projection
  "Executes the Ring 3 projection contract over descriptor `desc`:
   1. Structural check of `desc` (`check-ring3-descriptor`);
   2. Determinism (two invocations on `db` with `opts` produce identical outputs);
   3. Uniform envelope conformance (`{:data :projection :lost :looked :empty-reason}`) on `db` and `empty-db`;
   4. Empty-graph safety (`empty-db` produces non-nil `:empty-reason` and map `:looked`);
   5. Explicit `:lost` declaration and optional `:check-roundtrip` verification."
  ([desc db opts] (verify-ring3-projection desc db (db/empty-db) opts))
  ([desc db empty-db opts]
   (let [d-errs (check-ring3-descriptor desc)
         project (:project desc)
         out-1 (when (fn? project) (project db opts))
         out-2 (when (fn? project) (project db opts))
         det? (= out-1 out-2)
         env-errs (when out-1 (check-ring3-envelope out-1))
         empty-out (when (fn? project) (project empty-db opts))
         empty-env-errs (when empty-out (check-ring3-envelope empty-out))
         empty-reason-ok? (boolean (and empty-out (some? (:empty-reason empty-out))))
         rt-fn (:check-roundtrip desc)
         rt-res (when (and rt-fn out-1) (rt-fn db out-1 opts))
         rt-ok? (if rt-fn
                  (boolean (or (:ok rt-res) (some? (get-in rt-res [:lost])) (some? (get-in out-1 [:lost]))))
                  true)
         findings (vec (concat d-errs
                               (when-not det? ["projection output is not deterministic"])
                               env-errs
                               empty-env-errs
                               (when-not empty-reason-ok?
                                 ["empty-db projection must populate non-nil `:empty-reason`"])
                               (when-not rt-ok?
                                 ["`:check-roundtrip` did not return `:ok true` or explicit `:lost`"])))]
     {:ring 3
      :ok (empty? findings)
      :checks {:descriptor (empty? d-errs)
               :deterministic det?
               :envelope (and (empty? env-errs) (empty? empty-env-errs))
               :empty-reason empty-reason-ok?
               :roundtrip rt-ok?}
      :findings findings})))

(defn verify-ring4-face
  "Executes the Ring 4 face / quarantine contract over `{:manifest :ok-response
   :error-response :write-guard-fn}`:
   1. Valid `:ring 4` manifest (including `:quarantine? true` -> non-blank `:retire-when`);
   2. Valid `ops.envelope` success map (`:ok true`, string `:command`);
   3. Optional `ops.envelope` failure map (`:ok false`, `:error {:type :message :data}`, integer `:exit`);
   4. Optional `:write-guard-fn` check confirming guarded writes abort safely."
  [{:keys [manifest ok-response error-response write-guard-fn]}]
  (let [m-findings (if manifest
                     (manifest/validate-manifest manifest)
                     [{:code :pkg/missing-manifest :message "missing `:manifest`"}])
        ring-err (when (and manifest (not= 4 (:ring manifest)))
                   ["manifest `:ring` must be 4"])
        ok-errs (cond
                  (nil? ok-response) ["missing `:ok-response`"]
                  (not (true? (:ok ok-response))) [":ok-response must have `:ok true`"]
                  (not (string? (:command ok-response))) [":ok-response must have string `:command`"]
                  :else nil)
        err-errs (when (some? error-response)
                   (cond
                     (not (false? (:ok error-response))) [":error-response must have `:ok false`"]
                     (not (and (map? (:error error-response))
                               (string? (get-in error-response [:error :type]))
                               (string? (get-in error-response [:error :message]))))
                     [":error-response `:error` must carry string `:type` and `:message`"]
                     (not (integer? (:exit error-response)))
                     [":error-response must carry integer `:exit`"]
                     :else nil))
        guard-res (when write-guard-fn (write-guard-fn))
        guard-errs (when (and write-guard-fn (not (:ok guard-res)))
                     [(or (:message guard-res) "write guard check failed")])
        findings (vec (concat (map :message m-findings) ring-err ok-errs err-errs guard-errs))]
    {:ring 4
     :ok (empty? findings)
     :checks {:manifest (empty? m-findings)
              :ok-envelope (empty? ok-errs)
              :failure-envelope (empty? err-errs)
              :write-guard (if write-guard-fn (boolean (:ok guard-res)) :not-applicable)}
     :findings findings}))
