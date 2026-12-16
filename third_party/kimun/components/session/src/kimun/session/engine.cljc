(ns kimun.session.engine
  "Ring 2 persistent, incremental, and swappable engine protocol (`EngineStore`)
   plus watermark calculation over git blobs (`docs/v2/drafts/diseno-anillos-templates-y-paquetes.md`
   §2, `task-base-persistente-incremental-e-intercambiable-en-anillo-2`).

   Implements both `EngineStore` (warm open, watermark tracking, delta updates,
   canonical `db` hydration, PROV activities) and `DerivedEngine` (`sync!`,
   `query`, `verify`, `reset!`) for `:memory` and `:datalevin` backends."
  (:refer-clojure :exclude [reset!])
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [kimun.base.interface.canon :as canon]
            [kimun.base.interface.err :as err]
            [kimun.base.interface.merkle :as merkle]
            [kimun.graph.interface.db :as db]
            [kimun.ports.interface.datalevin :as datalevin]
            [kimun.ports.interface.default :as default-host]
            [kimun.ports.interface.git :as git]
            [kimun.ports.interface.treesitter :as ts]
            [kimun.projection.interface.write :as write-seen]
            [kimun.query.interface.datalog :as datalog]
            [kimun.pkg.interface.contracts :as contracts]))

(def engine-schema-version
  "Schema + extractor version included in every persisted `:kimun/watermark`."
  "3")

(defn datalevin-available?
  "True when the local Datalevin pod binary is discoverable via `ports.datalevin`."
  []
  (datalevin/available?))

(defprotocol EngineStore
  "Ring 2 persistent/swappable storage engine contract speaking canonical
   Ring 0 ops and DB maps."
  (engine-kind [this]
    "Keyword identifying this engine implementation (`:memory`, `:datalevin`, ...).")
  (capabilities [this]
    "Set of supported capability keywords (e.g. `#{:datalog :pull :warm-open :incremental}`).")
  (open-warm! [this config]
    "Opens or attaches storage according to `config` without clearing existing state.")
  (close-engine! [this]
    "Closes open connections or handles held by this engine.")
  (read-watermark [this]
    "Returns persisted `:kimun/watermark` map, or nil when absent/uninitialized.")
  (hydrate-db [this]
    "Losslessly reconstructs canonical Ring 0 `db` from persisted state, or nil when uninitialized.")
  (apply-delta! [this delta]
    "Atomically applies `{:retract-sources :db-after :delta-db :activity :watermark :full-sync?}`.")
  (query-engine [this q-spec inputs]
    "Evaluates Datalog query `q-spec` with `inputs` against the engine.")
  (pull-engine [this pattern eid]
    "Extracts entity map matching `pattern` for `eid`.")
  (engine-schema [this]
    "Returns active schema map for introspection.")
  (transact-raw! [this items]
    "Applies engine-native transaction items when requested (`d-transact!` raw mode).")
  (list-activities [this]
    "Returns persisted `prov:Activity` records sorted by `:at`."))

;; ---------------------------------------------------------------------------
;; Watermark computation (never touches .kimun/seen.edn)

(defn- clean-rel
  "Normalizes relative file path by trimming leading `./` and backslashes."
  [p]
  (-> (str p)
      (str/replace "\\" "/")
      (str/replace #"^(\./)+" "")))

(defn decl-fingerprint
  "Canonical SHA-256 fingerprint over sorted declaration sources `{:file :text}`."
  [host decl-sources]
  (let [entries (->> (or decl-sources [])
                     (map (fn [{:keys [file text]}]
                            [(clean-rel file) (str text)]))
                     (sort-by first)
                     vec)]
    (canon/digest host {:schema-version engine-schema-version
                        :parser-version ts/parser-version
                        :declarations entries})))

(defn compute-watermark
  "Computes the current project watermark without opening clean git-tracked
   files: `{:schema-version :parser-version :head :decl-fp :files {path sha}}`.
   Clean tracked files keep their git blob SHA; dirty/staged/untracked files
   in `file-paths` use their working-tree byte SHA-256."
  [host root decl-sources file-paths]
  (let [head (try (git/repo-head root)
                  (catch clojure.lang.ExceptionInfo _ nil))
        clean-blobs (or (when head (git/blob-hashes root [".kimun"])) {})
        dirty-paths (if head
                      (into #{}
                            (comp (map :path) (remove str/blank?))
                            (git/changed-since root head [".kimun"]))
                      (set file-paths))
        candidates (into #{}
                         (comp (map clean-rel)
                               (remove #(str/starts-with? % "kimun/")))
                         file-paths)
        files-map (reduce (fn [m p]
                            (if (and (contains? clean-blobs p) (not (contains? dirty-paths p)))
                              (assoc m p (get clean-blobs p))
                              (if-let [h (write-seen/file-hash (fs/path root p))]
                                (assoc m p (str "sha256:" h))
                                m)))
                          {}
                          (sort candidates))
        files-tree (merkle/build-tree host files-map)
        decl-leaves (into {}
                          (map (fn [{:keys [file text]}]
                                 [(clean-rel file) (canon/digest host (str text))]))
                          (or decl-sources []))]
    {:schema-version engine-schema-version
     :parser-version ts/parser-version
     :head head
     :decl-fp (decl-fingerprint host decl-sources)
     :decl-merkle-root (:root (merkle/build-tree host decl-leaves))
     :merkle-root (:root files-tree)
     :files-tree files-tree
     :files files-map}))

(defn diff-watermarks
  "Compares persisted `old-wm` with `new-wm` returning `{:mode :noop|:incremental-files|:rebuild
   :changed-files #{...} :deleted-files #{...}}`."
  [old-wm new-wm]
  (cond
    (or (nil? old-wm)
        (not= (:schema-version old-wm) (:schema-version new-wm))
        (not= (:parser-version old-wm) (:parser-version new-wm))
        (not= (:decl-fp old-wm) (:decl-fp new-wm)))
    {:mode :rebuild
     :changed-files (set (keys (:files new-wm)))
     :deleted-files #{}}

    (and (:files-tree old-wm) (:files-tree new-wm))
    (let [{:keys [changed? changed-branches changed-leaves deleted-leaves]}
          (merkle/diff-trees (:files-tree old-wm) (:files-tree new-wm))]
      (if-not changed?
        {:mode :noop :changed-files #{} :deleted-files #{}}
        {:mode :incremental-files
         :changed-branches changed-branches
         :changed-files changed-leaves
         :deleted-files deleted-leaves}))

    (= (:files old-wm) (:files new-wm))
    {:mode :noop :changed-files #{} :deleted-files #{}}

    :else
    (let [old-f (or (:files old-wm) {})
          new-f (or (:files new-wm) {})
          deleted (into #{} (remove #(contains? new-f %)) (keys old-f))
          changed (into #{}
                        (filter (fn [p] (not= (get old-f p) (get new-f p))))
                        (keys new-f))]
      {:mode :incremental-files
       :changed-files changed
       :deleted-files deleted})))

;; ---------------------------------------------------------------------------
;; PROV activity helper

(defn prov-activity
  "Builds a normalized `prov:Activity` record for an actor mutation/delta."
  [host {:keys [actor at retract-sources asserted-ids used-hashes]}]
  (let [at-ts (or at (str (java.time.Instant/now)))
        actor-str (or (when (not (str/blank? (str actor))) (str actor)) "kimun")
        base {:actor actor-str
              :at at-ts
              :retract-sources (vec (sort (or retract-sources [])))
              :generated (vec (sort (or asserted-ids [])))
              :used (vec (sort-by first (or used-hashes {})))}
        id (canon/digest host base)]
    (assoc base :id id)))

;; ---------------------------------------------------------------------------
;; In-memory engine

(defn make-memory-engine
  "Creates an in-memory `EngineStore` + `contracts/DerivedEngine` backed by pure
   Ring 0 `kimun.kernel.query.datalog`."
  ([] (make-memory-engine default-host/host))
  ([host]
   (let [state (atom {:db nil :idx nil :tx-data nil :watermark nil :activities []})]
     (reify
       EngineStore
       (engine-kind [_] :memory)
       (capabilities [_] #{:datalog :pull :incremental})
       (open-warm! [this _config] this)
       (close-engine! [_] nil)
       (read-watermark [_] (:watermark @state))
       (hydrate-db [_] (:db @state))
       (apply-delta! [_ {:keys [retract-sources db-after delta-db activity watermark full-sync?]}]
         (let [old-state @state
               old-db (:db old-state)
               old-idx (:idx old-state)
               base-db (or db-after
                           (when old-db
                             (if (seq retract-sources)
                               (db/retract-source-files old-db retract-sources)
                               old-db))
                           (db/empty-db))
               idx-d (cond
                       (and (not full-sync?)
                            old-idx
                            (realized? old-idx)
                            old-db
                            (identical? old-db base-db))
                       old-idx

                       (and (not full-sync?)
                            old-idx
                            (realized? old-idx)
                            old-db
                            (or (seq retract-sources) delta-db (not (identical? old-db base-db))))
                       (let [new-idx (datalog/apply-delta-to-indexes @old-idx old-db base-db retract-sources delta-db)]
                         (doto (delay new-idx) deref))

                       :else
                       (delay (datalog/db-indexes base-db)))
               tx-d (delay (datalog/db->tx-data host base-db))]
           (swap! state (fn [s]
                          (cond-> (assoc s :db base-db :idx idx-d :tx-data tx-d)
                            (some? watermark) (assoc :watermark watermark)
                            activity (update :activities conj activity))))
           {:ok true :propositions (count (:propositions base-db))}))
       (query-engine [_ q-spec inputs]
         (if-let [idx-d (:idx @state)]
           (apply datalog/q-with-indexes @idx-d q-spec inputs)
           (apply datalog/datalog-q (db/empty-db) q-spec inputs)))
       (pull-engine [_ pattern eid]
         (if-let [idx-d (:idx @state)]
           (datalog/pull-with-indexes @idx-d pattern eid)
           (datalog/db-pull (db/empty-db) pattern eid)))
       (engine-schema [_] datalog/kimun-schema)
       (transact-raw! [_ items]
         (err/raise :session/invalid-arg
                    "in-memory `d-transact!` expects kernel op maps `{:op ...}`"
                    {:tx items}))
       (list-activities [_] (vec (sort-by :at (:activities @state))))

       contracts/DerivedEngine
       (sync! [this db]
         (let [idx-d (delay (datalog/db-indexes db))
               tx-d (delay (datalog/db->tx-data host db))]
           (clojure.core/reset! state (assoc @state :db db :idx idx-d :tx-data tx-d))
           this))
       (query [_ q-spec]
         (let [{:keys [db idx]} @state]
           (when-not db
             (err/raise :pkg/engine-not-synced "Memory engine must be synced before query" {}))
           (datalog/q-with-indexes @idx q-spec)))
       (verify [_ db]
         (let [{cached-tx :tx-data} @state
               fresh-tx (datalog/db->tx-data host db)]
           {:ok (boolean (and cached-tx (= @cached-tx fresh-tx)))
            :cached-entities (if cached-tx (count @cached-tx) 0)
            :fresh-entities (count fresh-tx)}))
       (reset! [this]
         (clojure.core/reset! state {:db nil :idx nil :tx-data nil :watermark nil :activities []})
         this)))))

;; ---------------------------------------------------------------------------
;; Persistent Datalevin LMDB engine (v3 compact storage + KV DBIs + atomic swap)

(def ^:private meta-dbi "kimun-meta")
(def ^:private files-dbi "kimun-files")
(def ^:private acts-dbi "kimun-acts")
(def ^:private max-activities 500)
(def ^:private compact-delta-threshold 500)

(defn- ensure-dbis!
  "Opens the three companion LMDB KV sub-databases on `conn` and returns `kv`."
  [conn]
  (let [kv (datalevin/datalog-kv conn)]
    (datalevin/open-dbi! kv meta-dbi)
    (datalevin/open-dbi! kv files-dbi)
    (datalevin/open-dbi! kv acts-dbi)
    kv))

(defn- pull-reified-from-conn
  "Pulls compact reified proposition maps + referenced nodes + provenance from `conn`."
  [conn]
  (let [pattern [:prop/id :prop/r :prop/at-line :prop/seq :prop/extra-edn
                 {:prop/a datalog/compact-pull-attrs}
                 {:prop/b datalog/compact-pull-attrs}
                 {:prop/prov [:prov/file :prov/at-file :prov/context :prov/how :prov/by]}]]
    (vec (datalevin/q [:find [(list 'pull '?p pattern) '...]
                       :where ['?p :prop/id '_]]
                      conn))))

(defn- load-kv-files
  "Reads all `{source-file manifest}` entries from the `kimun-files` KV DBI."
  [kv]
  (into {} (datalevin/get-kv-range kv files-dbi)))

(defn- hydrate-db-from-disk
  "Reads persisted compact v3 state from `conn` KV DBIs and Datalog into Ring 0 `db`,
   returning nil when neither meta nor watermark is persisted."
  [host conn]
  (let [kv (ensure-dbis! conn)
        meta-kv (datalevin/get-kv kv meta-dbi "meta")
        wm (datalevin/get-kv kv meta-dbi "watermark")]
    (when (or (some? meta-kv) (some? wm))
      (datalog/compact-storage->db host
                                   (or meta-kv {})
                                   (load-kv-files kv)
                                   (pull-reified-from-conn conn)))))

(defn- retract-observed-eids
  "Finds Datalevin entity IDs of reified `:observed` propositions from `sources`."
  [conn sources]
  (if (empty? sources)
    []
    (vec (datalevin/q '[:find [?e ...]
                        :in $ [?f ...]
                        :where
                        [?e :prop/prov ?pv]
                        [?pv :prov/file ?f]
                        [?pv :prov/how :observed]]
                      conn (vec sources)))))

(defn- all-derived-eids
  "Finds all Datalevin entity IDs stored under compact v3 unique attributes."
  [conn]
  (->> [:prop/id :entity/id :prov/id]
       (mapcat (fn [a] (datalevin/q (vector :find ['?e '...] :where ['?e a '_]) conn)))
       distinct
       vec))

(defn- append-bounded-activity
  "Appends `activity` (when non-nil) to `old-acts`, keeping at most `max-activities`."
  [old-acts activity]
  (let [acts (cond-> (vec (or old-acts []))
               activity (conj activity))]
    (if (> (count acts) max-activities)
      (subvec acts (- (count acts) max-activities))
      acts)))

(defn- with-open-lock
  "Calls `f` holding an exclusive lock on `<dir>.open-lock` (nil `dir`: no lock). Two
   processes opening a store that does not exist yet raced: one created it and the
   other saw it half made (`Database requires migration`, 2026-12-10). Datalevin's own
   writers are ordered by LMDB once the environment exists; only creation needs this."
  [dir f]
  (if (str/blank? (str dir))
    (f)
    (let [lock-file (java.io.File. (str dir ".open-lock"))]
      (some-> (.getParentFile lock-file) (.mkdirs))
      (with-open [ch (java.nio.channels.FileChannel/open
                      (.toPath lock-file)
                      (into-array java.nio.file.OpenOption
                                  [java.nio.file.StandardOpenOption/CREATE
                                   java.nio.file.StandardOpenOption/WRITE]))]
        ;; Closing the channel (with-open) releases the lock; bb forbids `.release`.
        (.lock ch)
        (f)))))

(defn- open-or-set-aside!
  "Opens the Datalevin conn at `dir`. A durable store this pod cannot open (one written
   by another Datalevin version: 1.2.x does not read 1.1.0's) is moved to
   `<dir>.unreadable-<ms>`, said on stderr, and a new one is created: the store is
   derived, the next sync fills it. Call under `with-open-lock`."
  [dir]
  (try
    (datalevin/open-conn dir datalog/compact-base-schema)
    (catch Exception e
      (if (and (not (str/blank? (str dir))) (.exists (java.io.File. (str dir))))
        (let [aside (str dir ".unreadable-" (System/currentTimeMillis))]
          (binding [*out* *err*]
            (println (str "kimun: the store at " dir " could not be opened (" (ex-message e)
                          "); moved to " aside " and rebuilt")))
          (.renameTo (java.io.File. (str dir)) (java.io.File. aside))
          (datalevin/open-conn dir datalog/compact-base-schema))
        (throw e)))))

(defn- open-compact-conn!
  "Opens `conn` at `dir` (or ephemeral when nil), initializes KV DBIs, and syncs
   any persisted dynamic `:kimun.rel.*` schema attributes."
  [dir]
  (let [conn (with-open-lock dir #(open-or-set-aside! dir))
        kv (ensure-dbis! conn)
        saved-schema (datalevin/get-kv kv meta-dbi "schema")]
    (when (seq saved-schema)
      (datalevin/update-schema! conn saved-schema))
    {:conn conn
     :schema (merge datalog/compact-base-schema saved-schema)}))

(defn- write-compact-full!
  "Writes a full `compact` projection (`meta-kv`, `files-kv`, `schema`, `watermark`,
   `acts`, and `tx-data`) into an empty/clean `conn`."
  [conn compact watermark acts]
  (let [kv (ensure-dbis! conn)]
    (when (seq (:schema compact))
      (datalevin/update-schema! conn (:schema compact)))
    (let [kv-ops (cond-> [[:put meta-dbi "meta" (:meta-kv compact)]
                          [:put meta-dbi "schema" (:schema compact)]]
                   watermark
                   (conj [:put meta-dbi "watermark" (assoc watermark :deltas-since-compact 0)])
                   (seq acts)
                   (conj [:put acts-dbi "list" acts])
                   true
                   (into (for [[f mf] (:files-kv compact)] [:put files-dbi f mf])))]
      (datalevin/transact-kv! kv kv-ops)
      (when (seq (:tx-data compact))
        (datalevin/transact! conn (:tx-data compact))))))

(defn- rebuild-store-atomically!
  "Rebuilds the store of `st` from `payload-db` in place: retracts every derived
   entity, clears the KV DBIs and writes the full compact projection, all through
   LMDB transactions on the open environment (`dir`, or ephemeral when nil).

   It used to build a sibling `<dir>.next-…` and swap directories by rename. Other
   processes on the same repo (the resident, a cold `kimun`, tests) keep the LMDB
   environment open: after the swap their next write failed with `MDB_PROBLEM` and
   left the store unreadable (2026-12-09, twice in one evening). LMDB already orders
   writers across processes as long as nobody moves its files."
  [_host st dir payload-db watermark acts]
  (let [pdb (or payload-db (db/empty-db))
        max-seq (dec (count (:propositions pdb)))
        compact (-> (datalog/db->compact-storage _host pdb {:seq-offset 0})
                    (update :meta-kv assoc :max-seq max-seq))
        full-schema (merge datalog/compact-base-schema (:schema compact))
        conn (or (:conn @st)
                 (let [{:keys [conn schema]} (open-compact-conn! (when-not (str/blank? (str dir)) dir))]
                   (swap! st assoc :conn conn :schema schema)
                   conn))
        kv (ensure-dbis! conn)
        eids (all-derived-eids conn)]
    (when (seq eids)
      (datalevin/transact! conn (mapv #(vector :db/retractEntity %) eids)))
    (datalevin/clear-dbi! kv meta-dbi)
    (datalevin/clear-dbi! kv files-dbi)
    (datalevin/clear-dbi! kv acts-dbi)
    (write-compact-full! conn compact watermark acts)
    (swap! st assoc :schema full-schema :hydrated-cache payload-db)))

(defn make-datalevin-engine
  "Creates a Datalevin LMDB v3 `EngineStore` + `contracts/DerivedEngine`.
   Accepts optional `{:dir path :host host}`; nil `:dir` creates an ephemeral
   Datalevin pod connection."
  ([] (make-datalevin-engine {}))
  ([{:keys [dir host]}]
   (let [h (or host default-host/host)
         st (atom {:dir (when (and dir (not (str/blank? (str dir)))) (str dir))
                   :conn nil
                   :schema datalog/compact-base-schema
                   :hydrated-cache nil})]
     (letfn [(ensure-conn! []
               (or (:conn @st)
                   (let [{:keys [conn schema]} (open-compact-conn! (:dir @st))]
                     (swap! st assoc :conn conn :schema schema)
                     conn)))]
       (reify
         EngineStore
         (engine-kind [_] :datalevin)
         (capabilities [_] #{:datalog :pull :warm-open :incremental :persistent})
         (open-warm! [this config]
           (when-let [d (:dir config)]
             (swap! st assoc :dir (str d)))
           (ensure-conn!)
           this)
         (close-engine! [_]
           (when-let [conn (:conn @st)]
             (datalevin/close-conn conn)
             (swap! st assoc :conn nil :hydrated-cache nil))
           nil)
         (read-watermark [_]
           (let [conn (ensure-conn!)
                 kv (ensure-dbis! conn)]
             (datalevin/get-kv kv meta-dbi "watermark")))
         (hydrate-db [_]
           (or (:hydrated-cache @st)
               (let [hdb (hydrate-db-from-disk h (ensure-conn!))]
                 (when hdb
                   (swap! st assoc :hydrated-cache hdb))
                 hdb)))
         (apply-delta! [_ {:keys [retract-sources db-after delta-db activity watermark full-sync? seq-offset]}]
           (let [conn (ensure-conn!)
                 kv (ensure-dbis! conn)
                 old-acts (datalevin/get-kv kv acts-dbi "list")
                 acts' (append-bounded-activity old-acts activity)
                 old-wm (datalevin/get-kv kv meta-dbi "watermark")
                 deltas-n (inc (long (or (:deltas-since-compact old-wm) 0)))]
             (if (or full-sync?
                     (and (:dir @st) db-after (>= deltas-n compact-delta-threshold)))
               (do
                 (rebuild-store-atomically! h st (:dir @st) (or db-after delta-db) watermark acts')
                 {:ok true :rebuilt? true})
               (let [retract-set (set retract-sources)
                     old-files (if (seq retract-set) (load-kv-files kv) {})
                     candidate-datoms (into #{}
                                            (mapcat #(get-in old-files [% :direct-datoms]))
                                            retract-set)
                     remaining-datoms (if (seq candidate-datoms)
                                        (into #{}
                                              (mapcat (fn [[f mf]]
                                                        (when-not (contains? retract-set f)
                                                          (:direct-datoms mf))))
                                              old-files)
                                        #{})
                     direct-retracts (for [[aid attr v] candidate-datoms
                                           :when (not (contains? remaining-datoms [aid attr v]))]
                                       [:db/retract [:entity/id aid] attr v])
                     obs-eids (retract-observed-eids conn retract-set)
                     eid-retracts (map #(vector :db/retractEntity %) obs-eids)
                     retracts (vec (concat direct-retracts eid-retracts))
                     payload-db (or delta-db db-after)
                     old-meta (or (datalevin/get-kv kv meta-dbi "meta") {})
                     old-max-seq (long (or (:max-seq old-meta) -1))
                     eff-seq-offset (if delta-db
                                      (max (long (or seq-offset 0)) (inc old-max-seq))
                                      (long (or seq-offset 0)))
                     new-max-seq (if (and payload-db (seq (:propositions payload-db)))
                                   (+ eff-seq-offset (dec (count (:propositions payload-db))))
                                   old-max-seq)
                     compact (when payload-db
                               (datalog/db->compact-storage h payload-db {:seq-offset eff-seq-offset}))
                     old-schema (or (datalevin/get-kv kv meta-dbi "schema") {})
                     new-schema-attrs (when compact
                                        (into {}
                                              (remove (fn [[k _]] (contains? old-schema k)))
                                              (:schema compact)))
                     merged-schema (merge old-schema new-schema-attrs)
                     meta-source (or db-after delta-db)
                     merged-meta (cond
                                   compact
                                   (let [mnew (:meta-kv compact)]
                                     (cond-> (merge old-meta
                                                    (when meta-source
                                                      (cond-> (select-keys meta-source
                                                                           [:relations :types :type-bindings :views :projections :plugins :commands])
                                                        (seq (:hooks meta-source)) (assoc :hooks (:hooks meta-source))
                                                        (seq (:contexts meta-source)) (assoc :contexts (:contexts meta-source))
                                                        (some? (:store-namespace meta-source)) (assoc :store-namespace (:store-namespace meta-source))
                                                        (seq (:store-links meta-source)) (assoc :store-links (:store-links meta-source)))))
                                       true (assoc :max-seq new-max-seq
                                                   :direct-rels (merge-with into
                                                                            (or (:direct-rels old-meta) {})
                                                                            (:direct-rels mnew))
                                                   :reified-rels (into (or (:reified-rels old-meta) #{})
                                                                       (:reified-rels mnew)))))
                                   :else (assoc old-meta :max-seq new-max-seq))
                     del-file-ops (for [f retract-set :when (contains? old-files f)] [:del files-dbi f])
                     put-file-ops (for [[f mf] (:files-kv compact)] [:put files-dbi f mf])
                     kv-ops (vec (concat
                                  [[:put meta-dbi "meta" merged-meta]]
                                  (when (seq new-schema-attrs)
                                    [[:put meta-dbi "schema" merged-schema]])
                                  (when watermark
                                    [[:put meta-dbi "watermark" (assoc watermark :deltas-since-compact deltas-n)]])
                                  (when (seq acts')
                                    [[:put acts-dbi "list" acts']])
                                  del-file-ops
                                  put-file-ops))]
                 (when (seq retracts)
                   (datalevin/transact! conn retracts))
                 (when (seq new-schema-attrs)
                   (datalevin/update-schema! conn new-schema-attrs)
                   (swap! st update :schema merge new-schema-attrs))
                 (when (seq kv-ops)
                   (datalevin/transact-kv! kv kv-ops))
                 (when (seq (:tx-data compact))
                   (datalevin/transact! conn (:tx-data compact)))
                 (swap! st assoc :hydrated-cache db-after)
                 {:ok true :tx-count (+ (count retracts) (count (:tx-data compact)))}))))
         (query-engine [this q-spec inputs]
           (let [conn (ensure-conn!)
                 kv (ensure-dbis! conn)
                 meta-kv (datalevin/get-kv kv meta-dbi "meta")
                 rw (datalog/rewrite-query-for-compact q-spec (:direct-rels meta-kv) (:reified-rels meta-kv))]
             (if (= :datalevin (:mode rw))
               (apply datalevin/q (:query rw) conn inputs)
               (apply datalog/datalog-q (or (hydrate-db this) (db/empty-db)) q-spec inputs))))
         (pull-engine [this pattern eid]
           (let [pvars (into #{} (filter keyword?) (tree-seq coll? seq pattern))]
             (if (some #{:entity/label :term/ancestor :prop/edn} pvars)
               (datalog/db-pull (or (hydrate-db this) (db/empty-db)) pattern eid)
               (datalevin/pull (ensure-conn!) pattern eid))))
         (engine-schema [_]
           (ensure-conn!)
           (datalevin/schema (:conn @st)))
         (transact-raw! [_ items]
           (let [conn (ensure-conn!)]
             (datalevin/transact! conn items)
             (swap! st assoc :hydrated-cache nil)
             {:backend :datalevin :tx-count (count items)}))
         (list-activities [_]
           (let [conn (ensure-conn!)
                 kv (ensure-dbis! conn)]
             (->> (or (datalevin/get-kv kv acts-dbi "list") [])
                  (sort-by :at)
                  vec)))

         contracts/DerivedEngine
         (sync! [this db]
           (ensure-conn!)
           (rebuild-store-atomically! h st (:dir @st) db nil nil)
           this)
         (query [this q-spec]
           (query-engine this q-spec []))
         (verify [_ db]
           (let [conn (ensure-conn!)
                 hydrated (or (hydrate-db-from-disk h conn) (db/empty-db))
                 fresh-tx (datalog/db->tx-data h db)
                 hyd-tx (datalog/db->tx-data h hydrated)]
             {:ok (= fresh-tx hyd-tx)
              :cached-entities (count hyd-tx)
              :fresh-entities (count fresh-tx)}))
         (reset! [this]
           (let [conn (ensure-conn!)
                 kv (ensure-dbis! conn)
                 eids (all-derived-eids conn)]
             (when (seq eids)
               (datalevin/transact! conn (mapv #(vector :db/retractEntity %) eids)))
             (datalevin/clear-dbi! kv meta-dbi)
             (datalevin/clear-dbi! kv files-dbi)
             (datalevin/clear-dbi! kv acts-dbi)
             (swap! st assoc :hydrated-cache nil)
             this)))))))

(defn load-engine-configs
  "Loads optional external engine configurations from `$KIMUN_ENGINE_CONFIG`
   or `~/.config/kimun/engines.edn` (outside git). Returns `{}` when absent."
  ([] (load-engine-configs (System/getenv "KIMUN_ENGINE_CONFIG")))
  ([explicit-path]
   (let [home (System/getProperty "user.home")
         p (or (when (and explicit-path (not (str/blank? explicit-path))) explicit-path)
               (when (not (str/blank? home))
                 (str (fs/path home ".config" "kimun" "engines.edn"))))]
     (if (and p (fs/regular-file? p))
       (try (let [m (edn/read-string (slurp (str p)))]
              (if (map? m) m {}))
            (catch Exception _ {}))
       {}))))

(defn- file-byte-len
  "Returns byte length of regular file `path`, or 0 when absent."
  [path]
  (let [f (java.io.File. (str path))]
    (if (.isFile f) (.length f) 0)))

(defn compact-dir!
  "Rebuilds durable Datalevin LMDB store `dir` atomically into a fresh compact v3
   layout, dropping legacy DBIs and reclaiming LMDB free pages. Accepts `dir` path
   or `{:dir dir :host host}`.

   The answer is `{:compacted? false :reason :missing-dir|:uninitialized}` when there is
   nothing to rebuild, or `{:compacted? true :bytes-before :bytes-after :reclaimed}`. Note
   that `:reclaimed` is `(- bytes-before bytes-after)` and **can be negative**: the rebuild
   writes a fresh v3 layout, which on a tiny store is larger than what it replaces (probed
   2026-12-13: 81920 → 86016, `:reclaimed -4096`). A caller that wants to know whether to
   bother should read the number, not `:compacted?`."
  [dir-or-opts]
  (let [opts (if (map? dir-or-opts) dir-or-opts {:dir dir-or-opts})
        h (or (:host opts) default-host/host)
        dir (some-> (:dir opts) str)]
    (if (or (str/blank? dir) (not (fs/exists? dir)))
      {:compacted? false :reason :missing-dir :dir dir}
      (let [mdb (fs/path dir "data.mdb")
            bytes-before (file-byte-len mdb)
            {:keys [conn schema]} (open-compact-conn! dir)
            st (atom {:dir dir :conn conn :schema schema :hydrated-cache nil})]
        (try
          (let [kv (ensure-dbis! conn)
                wm (datalevin/get-kv kv meta-dbi "watermark")
                acts (datalevin/get-kv kv acts-dbi "list")
                hdb (hydrate-db-from-disk h conn)]
            (if (nil? hdb)
              (do
                (when-let [c (:conn @st)]
                  (datalevin/close-conn c)
                  (swap! st assoc :conn nil))
                {:compacted? false :reason :uninitialized :dir dir :bytes-before bytes-before})
              (do
                (rebuild-store-atomically! h st dir hdb wm acts)
                (when-let [c (:conn @st)]
                  (datalevin/close-conn c)
                  (swap! st assoc :conn nil))
                (let [bytes-after (file-byte-len mdb)]
                  {:compacted? true
                   :dir dir
                   :bytes-before bytes-before
                   :bytes-after bytes-after
                   :reclaimed (- bytes-before bytes-after)}))))
          (catch Throwable t
            (when-let [c (:conn @st)]
              (try (datalevin/close-conn c) (catch Throwable _ nil)))
            (throw t)))))))
