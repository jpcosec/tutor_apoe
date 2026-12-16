(ns kimun.ops.plugins
  "Ring 3 declarative plugin catalog, project session loader (backed by
   Datalevin when available or Ring 0 Datalog in memory), and built-in handlers
   for `eval`, `plugins`, and `types` plus governed project CLI/MCP plugins."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.walk :as walk]
            [kimun.analysis.interface.ast-compact :as ast-compact]
            [kimun.session.interface.session :as session]
            [kimun.ports.interface.default :as host]
            [kimun.ports.interface.git :as git]
            [kimun.graph.interface.db :as db]
            [kimun.base.interface.err :as err]
            [kimun.declare.interface.authoring :as authoring]
            [kimun.ops.sdk :as sexpr-sdk]
            [kimun.ops.envelope :as envelope]
            [kimun.typing.interface.typing :as typing]
            [kimun.declare.interface.declare :as declare]
            [kimun.declare.interface.propositions :as props]
            [kimun.declare.interface.reading :as reading]
            [kimun.declare.interface.reading-cache :as reading-cache]
            [kimun.models.interface.projection :as projection]
            [kimun.pkg.interface.resolver :as pkg-resolver]
            [kimun.session.interface.engine :as engine]))

(def project-dir
  "Convention directory holding governed declarations and plugins (`kimun/`)."
  "kimun")

(def spec
  "Shared `babashka.cli` option specifications for `eval`, `repl`, `plugins`,
   and `types` plugin groups."
  {:datalevin {:desc "Persist/query session through Datalevin LMDB under .kimun/datalevin" :coerce :boolean}
   :memory {:desc "Force pure in-memory Ring 0 Datalog backend instead of Datalevin pod" :coerce :boolean}
   :engine {:ref "KIND|NAME" :desc "Ring 2 storage engine (`memory`, `datalevin`, `auto`, or named entry in engines.edn)"}
   :cluster {:desc "Group inferred AST structures across files (`types compact`)" :coerce :boolean}
   :read-only {:desc "Reject expressions that mutate the DB (`eval --read-only`)" :coerce :boolean}
   :no-reading {:desc "Skip `(reading ...)` project scan when opening the session" :coerce :boolean}
   :tolerant {:desc "Isolate broken declaration files and missing includes instead of aborting" :coerce :boolean}
   :stdin {:desc "Read S-expression code from stdin (`eval --stdin`)" :coerce :boolean}
   :file {:alias :f :ref "FILE" :desc "Read input/query from FILE (`eval`, `sparql`)"}
   :min-run {:ref "N" :desc "Minimum consecutive block run length collapsed by `types compact` (default 3)"}
   :view {:ref "NAME|EDN" :desc "A declared view name or an EDN view spec (`view export`)"}
   :notation {:ref "ID" :desc "Notation id to draw the view with (`view export`)"}
   :out {:ref "FILE" :desc "File under the project root to write (`view export`)"}})

(def base-plugins
  "Declarative descriptors for Kimun's baseline CLI groups and core kernel plugins."
  [{:name "eval"
    :doc "Evaluate Clojure S-expressions and Datomic Datalog queries against the kernel DB/REPL"
    :commands {"eval" {:doc "Evaluate S-expression(s) (same as passing `'(...)'` directly)"}}}
   {:name "repl"
    :doc "Interactive or piped Clojure S-expression REPL over the kernel DB and plugins"
    :commands {"start" {:doc "Start stateful S-expression REPL loop reading stdin"}}}
   {:name "plugins"
    :doc "List and inspect active baseline and project-governed plugins (`kimun/plugins/*.clj`)"
    :commands {"list" {:doc "List all registered plugins and their commands"}
               "show" {:doc "Show details for one named plugin"}}}
   {:name "types"
    :doc "Inspect and validate universal types across documents, sections, code, and docstrings, and compact ASTs"
    :commands {"list" {:doc "List governed `def-type` schemas and `type-of` bindings"}
               "check" {:doc "Validate all bound targets against their universal type specs (exit 3 on violation)"}
               "compact" {:doc "Compact ASTs and infer structural schemas for paths (`--cluster` to group)"}}}
   {:name "declare"
    :doc "Evaluate declarations, inspect terms/propositions, resolve anchors, and generate views"
    :commands {"read" {:doc "Evaluate declarations and `(reading ...)` readers"}
               "add" {:doc "Append one declaration form to a `.clj` file"}
               "anchors" {:doc "Resolve `(at ...)` anchors against project files / git"}
               "terms" {:doc "List terms and dotted ancestors"}
               "about" {:doc "Query propositions by term, `--path`, or `--proposition ID`"}
               "members" {:doc "Expand `(files PATTERN)` against project paths"}
               "generate" {:doc "Run `(generated PATH RECIPE)` writers and detect orphans"}
               "preview" {:doc "Preview generated outputs without writing"}}}
   {:name "view"
    :doc "Export views drawn with a notation to the spec YAML specIR and sldb render"
    :commands {"export" {:doc "Write the specIR spec of a view (`--view NAME|EDN --notation ID [--out FILE]`)"}}}
   {:name "stores" :doc "Manage local content-addressed stores and git change sensing" :commands {}}
   {:name "models" :doc "Define, inspect, and evolve typed document models" :commands {}}
   {:name "graph" :doc "Query and analyze knowledge graphs (from `.kimun` store or governed declarations)" :commands {}}
   {:name "fields" :doc "Query and update typed fields" :commands {}}
   {:name "include" :doc "Check and materialize git-versioned include boundaries" :commands {}}
   {:name "doctor" :doc "Unified project diagnostics classifying expected, repairable, and error findings" :commands {}}
   {:name "code" :doc "Sandboxed read-only SDK Clojure Code Mode" :commands {}}
   {:name "serve" :doc "Expose Kimun CLI and DB surfaces over HTTP" :commands {}}
   {:name "mcp" :doc "Serve JSON-RPC Model Context Protocol tools over stdio" :commands {}}])

(defn project-root
  "Resolves project root from `cwd`: nearest ancestor containing `kimun/`, else
   the enclosing git repository root, else canonicalized `cwd`."
  [cwd]
  (let [abs (fs/real-path (fs/absolutize (or cwd ".")))
        with-kimun (->> (iterate fs/parent abs)
                        (take-while some?)
                        (filter #(fs/directory? (fs/path % project-dir)))
                        first)
        top (when-not with-kimun (some-> (git/repo-root abs) fs/real-path))]
    (or with-kimun top abs)))

(defn project-files
  "Sorted `*.clj` relative paths under `<root>/kimun/` (`[]` when absent)."
  [root]
  (let [dir (fs/path root project-dir)]
    (if (fs/directory? dir)
      (->> (fs/glob dir "**.clj")
           (filter fs/regular-file?)
           (map #(str/replace (str (fs/relativize root %)) "\\" "/"))
           sort
           vec)
      [])))

(defn project-sources
  "Reads `{:file rel :text ...}` entries for all `.clj` entries pinned via
   `kimun.lock.edn` (deduplicated against local files) and all `*.clj` under
   `<root>/kimun/`."
  [root]
  (let [local-rels (project-files root)
        local-reals (into #{}
                          (map (fn [f] (str (fs/real-path (fs/path root f)))))
                          local-rels)
        locked-items (->> (pkg-resolver/locked-clj-entries root)
                          (remove #(contains? local-reals (:real %))))]
    (into (mapv (fn [{:keys [abs rel]}]
                  {:file rel :text (slurp (str abs))})
                locked-items)
          (map (fn [f] {:file f :text (slurp (str (fs/path root f)))})
               local-rels))))

(defn project-reader
  "Returns `(fn [relative-path] text-or-nil)` safely scoped under `root`."
  [root]
  (fn [rel]
    (let [f (fs/path root rel)]
      (when (fs/regular-file? f)
        (slurp (str f))))))

(defn- walk-files
  "Non-hidden/project files relative to `root`, excluding `.git` and `.kimun`."
  [root]
  (->> (fs/glob root "**" {:hidden true})
       (remove #(or (fs/directory? %)
                    (re-find #"(^|/)(\.git|\.kimun)(/|$)" (str (fs/relativize root %)))))
       (map #(str/replace (str (fs/relativize root %)) "\\" "/"))
       sort
       vec))

(defn repo-files
  "Lists candidate project files using git tracked+untracked files when inside a
   repository, otherwise walking the directory tree."
  [root]
  (if-let [l (git/list-files root [".kimun"])]
    (vec (filter #(fs/regular-file? (fs/path root %)) l))
    (walk-files root)))

(defn project-propositions
  "Evaluates `<root>/kimun/**/*.clj` declarations and (unless `:declared-only`)
   runs `(reading ...)` readers over project files, returning
   `{:root :files :results :propositions :reading-errors}`."
  ([cwd] (project-propositions cwd {}))
  ([cwd {:keys [declared-only]}]
   (let [root (project-root cwd)
         sources (project-sources root)]
     (if (empty? sources)
       {:root (str root) :files [] :results [] :propositions [] :reading-errors []}
       (let [results (declare/read-project host/host sources {})
             declared (vec (mapcat :propositions results))
             rs (declare/readers results)]
         (if (or declared-only (empty? rs))
           {:root (str root)
            :files (mapv :file sources)
            :results results
            :propositions declared
            :reading-errors []}
           (let [ps (repo-files root)
                 rcache (reading-cache/open-cache root sources)
                 {:keys [emitted errors]} (reading/run rs ps {:read-now (project-reader root)
                                                             :exclude (into #{} (map :path) (declare/recipes results))
                                                             :cache (:cache-opt rcache)})]
             ((:flush! rcache))
             {:root (str root)
              :files (mapv :file sources)
              :results results
              :propositions (reading/combine declared emitted)
              :reading-errors errors})))))))

(defn- ops-from-emitted
  "Converts emitted `(reading ...)` propositions into `:assert` transaction ops."
  [emitted]
  (mapv (fn [p]
          (cond-> {:op :assert
                   :r (:r p)
                   :a (:a p)
                   :b (:b p)
                   :context (:context p)
                   :at (:at p)
                   :how (:how p)
                   :by (:by p)}
            (:source p) (assoc :source (:source p))
            (:sources p) (assoc :sources (:sources p))))
        emitted))

(defn declaration-or-lock-path?
  "True when relative path `rel` is a governed `.clj` declaration, `kimun.edn`,
   or `kimun.lock.edn` whose change requires reloading project declarations."
  [rel]
  (let [norm (authoring/normalize-rel-path (str rel))]
    (or (and (str/starts-with? norm (str project-dir "/"))
             (str/ends-with? norm ".clj"))
        (= norm "kimun.lock.edn")
        (= norm "kimun.edn"))))

(defn- incremental-reading-ops
  "Runs compiled readers `rs` directly on `changed-vec` without re-scanning
   project declarations or opening the git-blob cache."
  [root rs gen-paths changed-vec]
  (let [{:keys [emitted errors]} (reading/run rs changed-vec {:read-now (project-reader root)
                                                             :exclude gen-paths})]
    {:ops (ops-from-emitted emitted)
     :reading-errors errors}))

(defn reading-assert-ops
  "Computes `:assert` transaction ops emitted by `(reading ...)` readers under `root`.
   When `file-paths` is supplied, limits inspection to those project paths.
   When `tolerant?` is true, isolates broken `.clj` declaration files instead of aborting.
   Optional `opts`: `{:eval-cache atom :reading-mem-cache atom}`."
  ([root sources] (reading-assert-ops root sources nil false {}))
  ([root sources file-paths] (reading-assert-ops root sources file-paths false {}))
  ([root sources file-paths tolerant?] (reading-assert-ops root sources file-paths tolerant? {}))
  ([root sources file-paths tolerant? opts]
   (when (seq sources)
     (let [eval-opts {:eval-cache (or (:eval-cache opts) declare/eval-cache*)}
           t-res (when tolerant? (declare/read-project-tolerant host/host sources eval-opts))
           results (if tolerant?
                     (:results t-res)
                     (declare/read-project host/host sources eval-opts))
           rs (declare/readers results)
           gen-paths (into #{} (map :path) (declare/recipes results))]
       (if (seq rs)
         (let [ps (if (some? file-paths) (vec file-paths) (repo-files root))]
           (if (seq ps)
             (let [rcache (reading-cache/open-cache root sources
                                                    (cond-> {}
                                                      (:reading-mem-cache opts) (assoc :mem-cache (:reading-mem-cache opts))
                                                      (:no-disk-write? opts) (assoc :no-disk-write? true)))
                   {:keys [emitted errors]} (reading/run rs ps {:read-now (project-reader root)
                                                               :exclude gen-paths
                                                               :cache (:cache-opt rcache)})
                   _ ((:flush! rcache))
                   ops (ops-from-emitted emitted)]
               {:ops ops
                :readers rs
                :exclude gen-paths
                :reading-errors errors
                :decl-errors (vec (:errors t-res))})
             {:ops [] :readers rs :exclude gen-paths :reading-errors [] :decl-errors (vec (:errors t-res))}))
         {:ops [] :readers [] :exclude gen-paths :reading-errors [] :decl-errors (vec (:errors t-res))})))))

(declare projection-post-db-fn)

(def ^:private projection-by-prefix
  "Prefix of the `:by` of every proposition a `def-projection` ingest emits."
  "projection ")

(defn- projection-prop?
  "True when proposition `p` was emitted by a `def-projection` ingest."
  [p]
  (and (= :observed (:how p))
       (string? (:by p))
       (str/starts-with? (:by p) projection-by-prefix)))

(defn- projection-props-by-file
  "Source file → set of the projection propositions of `db` read from it."
  [db]
  (reduce (fn [m p]
            (if (projection-prop? p)
              (update m (db/prop-source-file p) (fnil conj #{}) p)
              m))
          {}
          (:propositions db)))

(defn- refresh-all-projections
  "Re-ingests every linked projection document of `db` (unchanged clean ones come
   from the git-blob reading cache) and replaces its projection propositions.
   Returns `{:db :files :state-extra}`: `:files` are the source files whose
   projection propositions changed."
  [root sources db cache-opts]
  (let [before (projection-props-by-file db)
        stripped (db/transact db host/host [{:op :retract-by :how :observed :by-prefix projection-by-prefix}])
        {:keys [ops state-extra]} ((projection-post-db-fn root sources cache-opts) stripped)
        db' (if (seq ops) (db/transact stripped host/host ops) stripped)
        after (projection-props-by-file db')]
    {:db db'
     :files (into #{} (remove #(= (get before %) (get after %))) (into (set (keys before)) (keys after)))
     :state-extra state-extra
     :work {:projection-docs (count (:projection-linked state-extra))}}))

(defn- refresh-projections
  "Brings the projection propositions of `db` up to date after `changed` files
   were edited or added and `deleted` ones removed (their `:observed`
   propositions already retracted from `db`). A document's propositions depend
   only on its own text and on the project's `id → path` map, kept in the session
   (`state` `:projection-ids`, `:projection-linked`): when no linked document
   appeared or disappeared and the map is the same, only the changed linked
   documents are read. Otherwise (or without that state) every linked document is
   re-ingested. Returns `{:db :files :state-extra :work}`; `db` unchanged when it
   declares no projection. `:work` `{:projection-docs n :full-ingest reason}` says how
   many documents were read and, when all were, why: `:no-state`,
   `:linked-deleted`, `:linked-set-changed` or `:ids-changed` (nil: incremental)."
  [root sources db cache-opts state changed deleted]
  (let [old-ids (:projection-ids state)
        old-linked (:projection-linked state)]
    (cond
      (empty? (db/projections db))
      {:db db :files #{} :work {:projection-docs 0}}

      (or (nil? old-ids) (nil? old-linked))
      (assoc-in (refresh-all-projections root sources db cache-opts) [:work :full-ingest] :no-state)

      (some old-linked deleted)
      (assoc-in (refresh-all-projections root sources db cache-opts) [:work :full-ingest] :linked-deleted)

      :else
      (let [paths (vec (sort changed))
            {:keys [ops id->path linked findings]}
            (if (seq paths)
              ((projection-post-db-fn root sources (assoc cache-opts :paths paths :known-ids old-ids)) db)
              {:id->path old-ids :linked #{}})
            same-linked? (every? #(= (contains? old-linked %) (contains? linked %)) paths)]
        (if-not (and same-linked? (= id->path old-ids))
          (assoc-in (refresh-all-projections root sources db cache-opts)
                    [:work :full-ingest] (if same-linked? :ids-changed :linked-set-changed))
          (let [reread (set paths)]
            {:db (if (seq ops) (db/transact db host/host ops) db)
             :work {:projection-docs (count linked)}
             :files linked
             :state-extra {:projection-report
                           (-> (:projection-report state)
                               (update :findings #(vec (concat (remove (comp reread :path) %) findings))))}}))))))

(defn apply-incremental-files!
  "The one incremental sync of project files into a live `session`: retracts the
   `:observed` propositions of `retract-set`, re-reads `changed-vec` with the
   cached compiled readers in `readers-cache` (small batches) or the declared
   ones, and, when the project declares `def-projection`s, re-ingests the linked
   documents and replaces the projection propositions. Declarations are not
   re-evaluated. The engine gets an exact per-file delta: every file whose
   propositions may differ is retracted and its propositions in `db-after` sent.
   `:activity-fn` `(fn [touched delta-db])` builds the `prov:Activity` of the delta
   and `:watermark` is stored with it. Returns `{:db-after :delta-db :touched
   :reading-errors :work}`; `:work` `{:files-read :retracted :projection-docs
   :full-ingest :touched}` is also kept in the session state as `:last-sync`, so
   a fall back to reading everything is visible (`:full-ingest` names why)."
  [root session retract-set changed-vec {:keys [sources readers-cache tol? cache-opts activity-fn watermark]}]
  (let [db0 (:db (session/snapshot session))
        retract-set (set retract-set)
        db-retracted (db/retract-source-files db0 retract-set)
        cached-rs (when readers-cache @readers-cache)
        rdata (when (seq changed-vec)
                (if (and cached-rs (<= (count changed-vec) 8))
                  (incremental-reading-ops root (:readers cached-rs) (:exclude cached-rs) changed-vec)
                  (let [srcs (or sources (project-sources root))
                        res (reading-assert-ops root srcs changed-vec tol? (or cache-opts {}))]
                    (when (and readers-cache res)
                      (reset! readers-cache {:readers (:readers res) :exclude (:exclude res)}))
                    res)))
        delta-ops (vec (:ops rdata))
        db-read (if (seq delta-ops)
                  (db/transact db-retracted host/host delta-ops)
                  db-retracted)
        {db-after :db proj-files :files state-extra :state-extra proj-work :work}
        (refresh-projections root (or sources (project-sources root)) db-read (or cache-opts {})
                             @(:state session) (set changed-vec) (remove (set changed-vec) retract-set))
        touched (into retract-set proj-files)
        kept (if (= retract-set touched)
               db-retracted
               (db/retract-source-files db0 touched))
        delta-props (filterv #(contains? touched (db/prop-source-file %)) (:propositions db-after))
        work (merge {:files-read (count changed-vec)
                     :retracted (count retract-set)
                     :touched (count touched)}
                    proj-work)
        delta-db (when (seq delta-props)
                   (assoc db-after
                          :propositions delta-props
                          :prop-index (into {} (map-indexed (fn [i p] [(:id p) i])) delta-props)))]
    (swap! (:state session) merge state-extra {:last-sync work})
    (session/apply-incremental! session db-after
                                (cond-> {:retract-sources touched
                                         :delta-db delta-db
                                         :seq-offset (count (:propositions kept))}
                                  activity-fn (assoc :activity (activity-fn touched delta-db))
                                  watermark (assoc :watermark watermark)))
    {:db-after db-after
     :delta-db delta-db
     :touched touched
     :reading-errors (vec (:reading-errors rdata))
     :work work}))

(defn projection-post-db-fn
  "Returns a `:post-db-fn` callback for `session/open` and `session/reload!`
   that ingests linked projection documents when `def-projection` specs exist,
   reusing git-blob cache when available. `opts` `:paths` limits the ingest to
   those files and `:known-ids` gives the `id → path` of the rest. The result
   carries `:id->path`, `:linked` and `:findings`; its `:state-extra` keeps the
   first two in the session (`:projection-ids`, `:projection-linked`)."
  ([root] (projection-post-db-fn root nil {}))
  ([root sources] (projection-post-db-fn root sources {}))
  ([root sources opts]
   (fn [db]
     (when (seq (db/projections db))
       (let [rcache (when sources
                      (reading-cache/open-cache root sources
                                                (cond-> {}
                                                  (:reading-mem-cache opts) (assoc :mem-cache (:reading-mem-cache opts))
                                                  (:no-disk-write? opts) (assoc :no-disk-write? true))))
             ing (projection/ingest-project db (or (:paths opts) (repo-files root)) (project-reader root)
                                            (cond-> {:roundtrip? false}
                                              (:known-ids opts) (assoc :known-ids (:known-ids opts))
                                              (:cache-opt rcache) (assoc :cache (:cache-opt rcache))))]
         (when rcache ((:flush! rcache)))
         {:ops (:ops ing)
          :id->path (:id->path ing)
          :linked (:linked ing)
          :findings (:findings ing)
          :state-extra {:projection-report (dissoc ing :ops :docs :id->path :linked)
                        :projection-ids (:id->path ing)
                        :projection-linked (:linked ing)}})))))

(defn- resolve-engine-choice
  "Resolves Ring 2 engine selection from `opts` (`:engine`, `:memory`,
   `:datalevin`) and existing `<root>/.kimun/datalevin` state."
  [root opts]
  (let [raw-eng (:engine opts)
        dtlv-dir (fs/path root ".kimun" "datalevin")]
    (cond
      (satisfies? engine/EngineStore raw-eng)
      {:engine-obj raw-eng
       :kind (engine/engine-kind raw-eng)
       :dir nil}

      (or (keyword? raw-eng) (and (string? raw-eng) (not (str/blank? raw-eng))))
      (let [ename (if (keyword? raw-eng) (name raw-eng) (str/trim (str raw-eng)))
            ekey (keyword (str/lower-case ename))]
        (case ekey
          :memory {:kind :memory :dir nil}
          :datalevin {:kind :datalevin :dir (str dtlv-dir)}
          :auto {:kind (if (engine/datalevin-available?) :datalevin :memory) :dir nil}
          (let [cfgs (engine/load-engine-configs)
                cfg (or (get cfgs ekey) (get cfgs ename))]
            (case (:kind cfg)
              :datalevin {:kind :datalevin :dir (or (:dir cfg) (str dtlv-dir))}
              :memory {:kind :memory :dir nil}
              (err/raise :engine/unsupported
                         (if cfg
                           (str "Engine `" ename "` has kind " (:kind cfg) " with no runtime adapter registered in this build")
                           (str "Unknown engine `" ename "`. Use memory, datalevin, auto, or configure ~/.config/kimun/engines.edn"))
                         {:engine ename :config cfg})))))

      (:memory opts)
      {:kind :memory :dir nil}

      (or (:datalevin opts) (fs/directory? dtlv-dir))
      {:kind :datalevin :dir (str dtlv-dir)}

      :else
      {:kind :auto :dir nil})))

(defn- open-warm-datalevin-session!
  "Opens a persistent Datalevin session under `dir-opt`, comparing the current
   git-blob watermark against the stored watermark to short-circuit on `:noop`,
   update only changed/deleted files on `:incremental-files`, or perform a full
   `:rebuild`."
  [root sources dir-opt opts session-box base-opts]
  (let [eng (engine/open-warm! (engine/make-datalevin-engine {:dir dir-opt :host host/host})
                               {:dir dir-opt})]
    (try
      (let [all-files (repo-files root)
            new-wm (engine/compute-watermark host/host root sources all-files)
            old-wm (engine/read-watermark eng)
            diff (engine/diff-watermarks old-wm new-wm)
            mode (:mode diff)
            tol? (boolean (:tolerant? base-opts))
            hdb (when (not= :rebuild mode) (engine/hydrate-db eng))]
        (cond
          (and (= :noop mode) hdb)
          (let [s (session/open (assoc base-opts
                                       :engine eng
                                       :datalevin-dir dir-opt
                                       :hydrated-db hdb
                                       :skip-sync? true
                                       :state-extra {:engine-mode :noop
                                                     :watermark new-wm}))]
            (reset! session-box s)
            {:root root
             :reading-errors []
             :declaration-errors (:declaration-errors (session/snapshot s))
             :session s})

          (and (= :incremental-files mode) hdb)
          (let [retract-set (into (:deleted-files diff) (:changed-files diff))
                changed-vec (vec (sort (:changed-files diff)))
                db-retracted (db/retract-source-files hdb retract-set)
                cache-opts (assoc (select-keys opts [:eval-cache :reading-mem-cache]) :no-disk-write? true)
                rdata (when (seq changed-vec)
                        (reading-assert-ops root sources changed-vec tol? cache-opts))
                rcache (when (and (seq changed-vec) (seq (db/projections db-retracted)))
                         (reading-cache/open-cache root sources
                                                   (cond-> {:no-disk-write? true}
                                                     (:reading-mem-cache opts) (assoc :mem-cache (:reading-mem-cache opts)))))
                ing (when (and (seq changed-vec) (seq (db/projections db-retracted)))
                      (projection/ingest-project db-retracted changed-vec (project-reader root)
                                                 (cond-> {:roundtrip? false}
                                                   (:cache-opt rcache) (assoc :cache (:cache-opt rcache)))))
                _ (when rcache ((:flush! rcache)))
                delta-ops (vec (concat (:ops rdata) (:ops ing)))
                db-after (db/transact db-retracted host/host delta-ops)
                delta-seed (assoc (db/empty-db) :relations (:relations db-retracted))
                delta-db (db/transact delta-seed host/host delta-ops)
                activity (engine/prov-activity host/host
                                               {:actor (or (:actor opts) "kimun")
                                                :retract-sources retract-set
                                                :asserted-ids (mapv :id (:propositions delta-db))
                                                :used-hashes (select-keys (:files new-wm) (vec retract-set))})
                _ (engine/apply-delta! eng {:retract-sources retract-set
                                            :db-after db-after
                                            :delta-db delta-db
                                            :activity activity
                                            :watermark new-wm
                                            :seq-offset (count (:propositions db-retracted))})
                state-extra (cond-> {:engine-mode :incremental-files
                                     :changed-files changed-vec
                                     :deleted-files (vec (sort (:deleted-files diff)))
                                     :watermark new-wm}
                              ing (assoc :projection-report (dissoc ing :ops :docs)))
                s (session/open (assoc base-opts
                                       :engine eng
                                       :datalevin-dir dir-opt
                                       :hydrated-db db-after
                                       :skip-sync? true
                                       :state-extra state-extra))]
            (reset! session-box s)
            {:root root
             :reading-errors (vec (or (:reading-errors rdata) []))
             :declaration-errors (:declaration-errors (session/snapshot s))
             :session s})

          :else
          (let [cache-opts (assoc (select-keys opts [:eval-cache :reading-mem-cache]) :no-disk-write? true)
                rdata (reading-assert-ops root sources all-files tol? cache-opts)
                s (session/open (assoc base-opts
                                       :engine eng
                                       :datalevin-dir dir-opt
                                       :sources sources
                                       :post-source-ops (:ops rdata)
                                       :post-db-fn (projection-post-db-fn root sources cache-opts)
                                       :watermark new-wm
                                       :state-extra {:engine-mode :rebuild
                                                     :watermark new-wm}))]
            (reset! session-box s)
            {:root root
             :reading-errors (vec (or (:reading-errors rdata) []))
             :declaration-errors (:declaration-errors (session/snapshot s))
             :session s})))
      (catch Throwable t
        (try (engine/close-engine! eng) (catch Throwable _ nil))
        (throw t)))))

(defn open-project-session
  "Opens a live `kimun.lib.session.session` loaded with `base-plugins`, all governed
   declarations and plugins under `<root>/kimun/`, `(reading ...)` facts
   (unless `:no-reading` option is set), and the full Ring 3 S-expression SDK
   (`kimun.ops.sdk`). Chooses persistent Datalevin warm/incremental open when
   `--datalevin`, `--engine datalevin`, or existing `.kimun/datalevin` is active;
   `:memory` when `--memory` / `--engine memory` is passed; else `:auto`."
  ([cwd] (open-project-session cwd {}))
  ([cwd opts]
   (let [root (project-root cwd)
         sources (project-sources root)
         {:keys [engine-obj kind dir]} (resolve-engine-choice root opts)
         allow-writes? (not (:read-only opts))
         tol? (boolean (or (:tolerant? opts) (:tolerant opts)))
         cache-opts (select-keys opts [:eval-cache :reading-mem-cache])
         post-db-fn (when-not (:no-reading opts)
                      (projection-post-db-fn root sources cache-opts))
         session-box (atom nil)
         readers-cache (or (:readers-cache-atom opts) (atom nil))
         synced-files (or (:synced-files-atom opts) (atom #{}))
         full-reload! (fn []
                        (when-let [s @session-box]
                          (let [srcs (project-sources root)
                                rdata (when-not (:no-reading opts)
                                        (reading-assert-ops root srcs nil tol? cache-opts))]
                            (when rdata
                              (reset! readers-cache {:readers (:readers rdata) :exclude (:exclude rdata)}))
                            (reset! synced-files #{})
                            (session/reload! s {:sources srcs
                                                :post-source-ops (:ops rdata)
                                                :post-db-fn (projection-post-db-fn root srcs cache-opts)
                                                :tolerant? tol?}))))
         reload-fn (fn
                     ([] (full-reload!))
                     ([changed-paths]
                      (let [paths (->> (if (string? changed-paths) [changed-paths] changed-paths)
                                       (remove nil?)
                                       (map #(authoring/normalize-rel-path (str %)))
                                       distinct
                                       vec)
                            s @session-box]
                        (if (and s
                                 (seq paths)
                                 (not (:no-reading opts))
                                 (every? #(not (declaration-or-lock-path? %)) paths))
                          (do
                            (apply-incremental-files! root s (set paths) paths
                                                      {:readers-cache readers-cache
                                                       :tol? tol?
                                                       :cache-opts cache-opts})
                            (swap! synced-files into paths)
                            (db/summary (:db (session/snapshot s))))
                          (full-reload!)))))
         extra-fns (sexpr-sdk/make-sdk-fns {:root root
                                            :session-box session-box
                                            :allow-writes? allow-writes?
                                            :reload-fn reload-fn
                                            :cache-opts cache-opts})
         base-opts {:host host/host
                    :root (str root)
                    :base-plugins base-plugins
                    :extra-fns extra-fns
                    :allow-writes? allow-writes?
                    :tolerant? tol?}]
     (if (and (= :datalevin kind) dir (not engine-obj) (not (:no-reading opts)))
       (assoc (open-warm-datalevin-session! root sources dir opts session-box base-opts)
              :readers-cache readers-cache
              :synced-files synced-files)
       (let [reading-data (when-not (:no-reading opts)
                            (reading-assert-ops root sources nil tol? cache-opts))
             _ (when reading-data
                 (reset! readers-cache {:readers (:readers reading-data) :exclude (:exclude reading-data)}))
             session (session/open (cond-> (assoc base-opts
                                                  :sources sources
                                                  :post-source-ops (:ops reading-data)
                                                  :post-db-fn post-db-fn
                                                  :datalevin-dir dir
                                                  :backend kind)
                                     engine-obj (assoc :engine engine-obj)))]
         (reset! session-box session)
         {:root root
          :reading-errors (vec (or (:reading-errors reading-data) []))
          :declaration-errors (:declaration-errors (session/snapshot session))
          :readers-cache readers-cache
          :synced-files synced-files
          :session session})))))

(defn with-project-session
  "Opens a project session via `open-project-session`, invokes `(f info)`, and
   guarantees `session/close!` in `finally`."
  [cwd opts f]
  (let [info (open-project-session cwd opts)]
    (try
      (f info)
      (finally
        (session/close! (:session info))))))

(defn safe-data
  "Normalizes evaluated Clojure data so functions/vars/objects print safely across
   JSON and EDN envelopes while preserving maps, vectors, sets, and scalars."
  [v]
  (walk/postwalk
   (fn [x]
     (if (or (nil? x) (string? x) (number? x) (boolean? x) (keyword? x)
             (symbol? x) (map? x) (vector? x) (set? x))
       x
       (if (seq? x)
         (vec x)
         (pr-str x))))
   v))

(defn session-backend
  "Returns keyword `:datalevin`, `:memory`, or active engine kind describing
   the session DB."
  [session]
  (if-let [eng (:engine @(:state session))]
    (engine/engine-kind eng)
    :memory))

(defn eval-command
  "Evaluates expression `args` (or `-f FILE`, or `--stdin`) against a live
   project session (`kimun eval` and direct `kimun '(...)'`). Respects
   `--read-only`, `--datalevin`, `--memory`, and `--no-reading`."
  [args opts {:keys [cwd]}]
  (let [file-arg (or (:file opts) (:f opts))
        code (cond
               (and (string? file-arg) (not (str/blank? file-arg)))
               (let [p (let [raw (fs/path file-arg)]
                         (if (fs/absolute? raw) raw (fs/path cwd raw)))]
                 (when-not (fs/regular-file? p)
                   (err/raise :file/not-found (str "S-expression file not found: " file-arg) {:file file-arg}))
                 (str/trim (slurp (str p))))

               (:stdin opts)
               (str/trim (slurp *in*))

               :else
               (str/trim (str/join " " args)))]
    (when (str/blank? code)
      (err/raise :cli/usage "`eval` needs a Clojure S-expression (inline, -f FILE, or --stdin), e.g. `kimun '(summary)'`" {:group "eval"}))
    (with-project-session cwd opts
      (fn [{:keys [root session declaration-errors]}]
        (let [before (:db (session/snapshot session))
              {:keys [value db]} (session/eval! session code)
              backend (session-backend session)]
          (if (and (:read-only opts) (not= before db))
            (envelope/failure :eval/read-only
                              "expression attempted to mutate the DB in --read-only mode"
                              {:backend backend}
                              3)
            (envelope/ok "eval"
                         {:data (cond-> {:root (str root)
                                         :backend backend
                                         :value (safe-data value)
                                         :summary (db/summary db)}
                                  (seq declaration-errors)
                                  (assoc :declaration-errors (safe-data declaration-errors)))})))))))

(defn- sanitize-tool-part
  "Normalizes a plugin or command name segment into an MCP-safe identifier."
  [s]
  (-> (str s)
      (str/replace #"[^A-Za-z0-9_]+" "_")
      (str/replace #"^_+|_+$" "")))

(defn plugin-catalog
  "Returns sorted plugin descriptors merged from `base-plugins` and governed
   plugins loaded in `db`."
  [db]
  (let [cmds-by-plugin (group-by :plugin (vals (db/commands db)))
        ps (db/plugins db)]
    (->> (sort (keys ps))
         (mapv (fn [pname]
                 (let [p (get ps pname)
                       cmds (mapv (fn [c]
                                    (cond-> {:name (:name c)
                                             :doc (get-in c [:spec :doc])
                                             :read-only (boolean (get-in c [:spec :read-only]))}
                                      (get-in c [:spec :mcp]) (assoc :mcp (get-in c [:spec :mcp]))
                                      (:at c) (assoc :at (:at c))))
                                  (sort-by :name (get cmds-by-plugin pname)))
                       origin (if (= "base" (:context p)) :base :governed)]
                   (cond-> {:name pname
                            :origin origin
                            :doc (get-in p [:spec :doc])
                            :commands cmds}
                     (:at p) (assoc :at (:at p)))))))))

(defn plugins-dispatch
  "Dispatches `kimun plugins [list|show NAME]`."
  [sub args opts {:keys [cwd]}]
  (let [action (or sub "list")]
    (when (and (contains? #{"list"} action) (seq args))
      (err/raise :cli/usage (str "`plugins " action "` takes no arguments, got " (pr-str (vec args)))
                 {:group "plugins" :subcommand action :args (vec args)}))
    (with-project-session cwd (assoc opts :no-reading true)
      (fn [{:keys [root session]}]
        (let [db (:db (session/snapshot session))
              cat (plugin-catalog db)]
          (case action
            "list"
            (let [freqs (frequencies (map :origin cat))]
              (envelope/ok "plugins list"
                           {:data {:root (str root)
                                   :plugins cat
                                   :summary {:total (count cat)
                                             :base (get freqs :base 0)
                                             :governed (get freqs :governed 0)}}}))

            "show"
            (let [nm (first args)]
              (when (str/blank? nm)
                (err/raise :cli/usage "`plugins show` needs a plugin NAME" {:group "plugins" :subcommand "show"}))
              (if-let [entry (first (filter #(= nm (:name %)) cat))]
                (envelope/ok "plugins show" {:data (assoc entry :root (str root))})
                (envelope/failure :plugins/missing
                                  (str "unknown plugin: `" nm "`")
                                  {:plugin nm}
                                  1)))

            (envelope/failure :cli/usage
                              (str "unknown subcommand `plugins " action "`; expected: list, show")
                              {:group "plugins" :subcommand action :known ["list" "show"]}
                              6)))))))

(defn- compact-paths
  "Resolves target paths (all project paths when none given) for `types compact`."
  [root args]
  (if (seq args)
    (mapv (fn [a]
            (let [abs (if (fs/absolute? a) (fs/path a) (fs/path root a))
                  norm (fs/normalize abs)]
              (when-not (fs/regular-file? norm)
                (err/raise :types/missing (str "file not found: " a) {:path a}))
              (let [rel (if (fs/starts-with? norm root)
                          (str/replace (str (fs/relativize root norm)) "\\" "/")
                          (str norm))]
                {:path rel :text (slurp (str norm))})))
          args)
    (into []
          (keep (fn [rel]
                  (let [p (fs/path root rel)]
                    (when (fs/regular-file? p)
                      {:path rel :text (slurp (str p))}))))
          (repo-files root))))

(defn- parse-min-run
  "Parses `--min-run N` integer >= 1 (default 3) or raises `:cli/usage`."
  [opts]
  (if-let [v (:min-run opts)]
    (let [n (if (integer? v) v (parse-long (str v)))]
      (if (and n (>= n 1))
        n
        (err/raise :cli/usage (str "--min-run must be an integer >= 1, got " (pr-str v)) {:option "min-run"})))
    3))

(defn types-dispatch
  "Dispatches `kimun types [list|check|compact]`."
  [sub args opts {:keys [cwd]}]
  (let [action (or sub "list")]
    (when (and (= "list" action) (seq args))
      (err/raise :cli/usage (str "`types list` takes no arguments, got " (pr-str (vec args)))
                 {:group "types" :subcommand action :args (vec args)}))
    (case action
      "list"
      (with-project-session cwd (assoc opts :no-reading true)
        (fn [{:keys [root session]}]
          (let [db (:db (session/snapshot session))
                types-m (db/types db)
                bindings (db/typed-nodes db)]
            (envelope/ok "types list"
                         {:data {:root (str root)
                                 :types types-m
                                 :bindings bindings
                                 :summary {:types (count types-m)
                                           :bindings (count bindings)}}}))))

      "check"
      (with-project-session cwd opts
        (fn [{:keys [root session]}]
          (let [db (:db (session/snapshot session))
                res (typing/validate host/host db {:read-now (project-reader root)})
                data (assoc res :root (str root))]
            (if (:ok? res)
              (envelope/ok "types check" {:data data})
              (envelope/failure :types/invalid
                                (str (:invalid res) " of " (:checked res) " typed targets failed validation")
                                data
                                3)))))

      "compact"
      (let [root (project-root cwd)
            min-run (parse-min-run opts)
            items (compact-paths root args)
            compacted (mapv (fn [{:keys [path text]}]
                              (assoc (ast-compact/compact-ast host/host path text {:min-run min-run})
                                     :structure (ast-compact/infer-structure host/host path text)))
                            items)
            cluster? (or (:cluster opts) (> (count items) 1))
            data (cond-> {:root (str root)
                          :files compacted
                          :summary {:files (count compacted)
                                    :original-blocks (reduce + (map :original-blocks compacted))
                                    :compacted-nodes (reduce + (map :compacted-nodes compacted))}}
                   cluster? (assoc :clusters (ast-compact/cluster-structures host/host items)))]
        (envelope/ok "types compact" {:data data}))

      (envelope/failure :cli/usage
                        (str "unknown subcommand `types " action "`; expected: list, check, compact")
                        {:group "types" :subcommand action :known ["list" "check" "compact"]}
                        6))))

(defn- view-arg
  "The view of `kimun view export --view V`: an EDN spec map when `V` starts
   with `{` (read as data, never evaluated), else a declared view name."
  [v]
  (when-not (and (string? v) (not (str/blank? v)))
    (err/raise :cli/usage "`view export` needs --view NAME or --view '{EDN spec}'" {:group "view"}))
  (if (str/starts-with? (str/triml v) "{")
    (let [m (err/rescue-any (fn [e] (err/raise :cli/usage (str "--view is not an EDN map: " (ex-message e)) {:group "view" :view v}))
                            (edn/read-string v))]
      (when-not (map? m)
        (err/raise :cli/usage "--view must be a view name or an EDN map" {:group "view" :view v}))
      m)
    (str/trim v)))

(defn view-dispatch
  "Dispatches `kimun view export --view NAME|EDN --notation ID [--out FILE]`:
   the specIR spec YAML of the view drawn with the notation, checked by
   reading it back (SDK `export-check`), written to FILE confined under the
   project root, or returned as `:yaml` without `--out`. Either way the data
   carries `:projection` (rules, what it conserves and `:lost`, what did not
   come back)."
  [sub _args opts {:keys [cwd]}]
  (if (not= "export" sub)
    (envelope/failure :cli/usage
                      (str "unknown subcommand `view " sub "`; expected: export")
                      {:group "view" :subcommand sub :known ["export"]}
                      6)
    (let [x (view-arg (:view opts))
          nid (:notation opts)
          _ (when-not (and (string? nid) (not (str/blank? nid)))
              (err/raise :cli/usage "`view export` needs --notation ID" {:group "view"}))
          out (:out opts)]
      (with-project-session cwd (assoc opts :read-only true)
        (fn [{:keys [root session]}]
          (let [target (when (some? out) (authoring/safe-project-path root (str out) {:must-exist? false}))
                {:keys [yaml projection]} (:value (session/eval! session (pr-str (list 'export-check (list 'quote x) (str nid)))))
                data {:root (str root) :notation (str nid) :bytes (count (.getBytes ^String yaml "UTF-8"))
                      :projection projection}]
            (if target
              (do (some-> (fs/parent (:abs target)) fs/create-dirs)
                  (spit (str (:abs target)) yaml)
                  (envelope/ok "view export" {:data (assoc data :out (:rel target))}))
              (envelope/ok "view export" {:data (assoc data :yaml yaml)}))))))))

(defn has-project-sources?
  "True when `root` has local `kimun/**/*.clj` files or `.clj` entries pinned via `kimun.lock.edn`."
  [root]
  (boolean (or (seq (project-files root))
               (seq (pkg-resolver/locked-clj-entries root)))))

(defn dispatch-governed-in-session
  "Looks up and executes governed plugin command (`group` / `sub`) against an
   already-open `session`. Returns `nil` when `group` is not declared in
   `session`, or an envelope map when `group` exists."
  [session group sub args opts ctx]
  (let [{:keys [db handlers]} (session/snapshot session)
        known? (boolean (or (get (db/plugins db) group)
                            (some #(str/starts-with? % (str group "/")) (keys handlers))))]
    (when known?
      (let [cmd-names (set (map (comp :name val) (db/commands db group)))
            chosen-sub (cond
                         (some? sub) sub
                         (contains? handlers (str group "/default")) "default"
                         (contains? handlers (str group "/run")) "run"
                         (= 1 (count cmd-names)) (first cmd-names)
                         :else nil)
            cmd-key (str group "/" chosen-sub)]
        (cond
          (nil? chosen-sub)
          (envelope/failure :cli/usage
                            (str "missing subcommand for plugin `" group "`; known: " (str/join ", " (sort cmd-names)))
                            {:group group :known (vec (sort cmd-names))}
                            6)

          (not (contains? handlers cmd-key))
          (envelope/failure :cli/usage
                            (str "unknown subcommand `" group " " chosen-sub "`; known: " (str/join ", " (sort cmd-names)))
                            {:group group :subcommand chosen-sub :known (vec (sort cmd-names))}
                            6)

          :else
          (let [res (session/dispatch! session group chosen-sub (vec args) opts ctx)]
            (if (and (map? res) (boolean? (:ok res)) (contains? res :command))
              res
              (envelope/ok (str group " " chosen-sub)
                           {:data (safe-data res)}))))))))

(defn dispatch-governed
  "Looks up and executes a project-governed plugin command (`group` / `sub`) in
   `<root>/kimun/` or pinned via `kimun.lock.edn`. First checks lightweight
   metadata (`:no-reading true :memory true`) so unknown commands short-circuit
   to `nil` without spawning Datalevin or scanning project files."
  [group sub args opts {:keys [cwd] :as ctx}]
  (let [root (project-root cwd)]
    (when (has-project-sources? root)
      (let [exists? (with-project-session cwd (assoc opts :no-reading true :memory true)
                      (fn [{:keys [session]}]
                        (let [{:keys [db handlers]} (session/snapshot session)]
                          (boolean (or (get (db/plugins db) group)
                                       (some #(str/starts-with? % (str group "/")) (keys handlers)))))))]
        (when exists?
          (with-project-session cwd opts
            (fn [{:keys [session]}]
              (dispatch-governed-in-session session group sub args opts ctx))))))))

(defn- mcp-schema-for
  "Builds an MCP JSON Schema object for a governed plugin command spec."
  [cmd-spec]
  (let [mcp-cfg (:mcp cmd-spec)
        arg-key (when (map? mcp-cfg) (:arg mcp-cfg))
        props (cond
                (and (map? mcp-cfg) (map? (:properties mcp-cfg)))
                (:properties mcp-cfg)

                (string? arg-key)
                {(keyword arg-key) {:type "string" :description (or (:arg-doc mcp-cfg) (str arg-key " argument"))}}

                :else
                {:args {:type "array" :items {:type "string"} :description "Positional CLI arguments for the plugin command"}})
        req (when (and (map? mcp-cfg) (seq (:required mcp-cfg)))
              (vec (:required mcp-cfg)))]
    (cond-> {:type "object" :properties props :additionalProperties false}
      (seq req) (assoc :required req))))

(defn governed-mcp-tools
  "Discovers governed plugin commands under `<cwd>/kimun/` or `kimun.lock.edn`
   marked `:mcp` truthy and returns MCP tool table entries
   `{:name :read-only :description :inputSchema :argv}`."
  [cwd]
  (let [root (project-root cwd)]
    (if-not (has-project-sources? root)
      []
      (try
        (with-project-session cwd {:no-reading true :memory true}
          (fn [{:keys [session]}]
            (let [db (:db (session/snapshot session))]
              (vec (for [[_ {:keys [plugin name spec context]}] (sort-by key (db/commands db))
                         :when (and (:mcp spec) (not= "base" context))]
                     (let [mcp-cfg (:mcp spec)
                           arg-key (when (map? mcp-cfg) (:arg mcp-cfg))
                           tname (str "kimun_" (sanitize-tool-part plugin) "_" (sanitize-tool-part name))]
                       {:name tname
                        :read-only (boolean (get spec :read-only true))
                        :description (or (:doc spec) (str "Governed plugin command `" plugin " " name "`"))
                        :inputSchema (mcp-schema-for spec)
                        :argv (fn [a]
                                (let [extra (cond
                                              (string? arg-key) (when-let [v (get a arg-key)] [(str v)])
                                              :else (vec (get a "args")))]
                                  (into [plugin name] extra)))}))))))
        (catch #?(:clj Throwable :cljs :default) _
          [])))))
