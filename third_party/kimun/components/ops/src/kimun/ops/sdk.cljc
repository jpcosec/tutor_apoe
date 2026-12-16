(ns kimun.ops.sdk
  "Ring 3 S-expression SDK injected into `kimun.lib.session.session`: exposes
   project files, declared/reading anchors, universal type checks, AST
   compaction, Kernel DB graph queries/analytics, generated previews/writers,
   block decomposition/recomposition authoring, and atomic declaration appends
   so Clojure, Python, JS, MCP, and HTTP clients can compose every Kimun
   capability via S-expressions."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [kimun.session.interface.engine :as engine]
            [kimun.session.interface.session :as session]
            [kimun.ops.author :as author]
            [kimun.ports.interface.default :as host]
            [kimun.ports.interface.git :as git]
            [kimun.ports.interface.seen :as seen]
            [kimun.graph.interface.db :as db]
            [kimun.action.interface.hooks :as hooks]
            [kimun.action.interface.contributions :as contributions]
            [kimun.ports.interface.contributor :as contributor]
            [kimun.ops.contrib :as contrib]
            [clojure.tools.reader :as tools-reader]
            [clojure.tools.reader.reader-types :as reader-types]
            [kimun.ports.interface.exec :as exec]
            [kimun.base.interface.err :as err]
            [kimun.base.interface.ref :as ref]
            [kimun.session.interface.repl :as repl]
            [kimun.declare.interface.amend :as amend]
            [kimun.declare.interface.authoring :as authoring]
            [kimun.declare.interface.propagate :as propagate]
            [kimun.support.interface.support :as support]
            [kimun.typing.interface.typing :as typing]
            [kimun.views.interface.views :as views]
            [kimun.projection.interface.write :as write-seen]
            [kimun.declare.interface.declare :as declare]
            [kimun.ops.declare :as ops-decl]
            [kimun.anchoring.interface.declared :as declared-anchors]
            [kimun.languages.interface.languages :as languages]
            [kimun.declare.interface.generate :as generate]
            [kimun.declare.interface.propositions :as props]
            [kimun.declare.interface.reading :as reading]
            [kimun.declare.interface.reading-cache :as reading-cache]
            [kimun.models.interface.extract :as extract]
            [kimun.models.interface.projection :as projection]
            [kimun.rdf.interface.process :as rdf-process]
            [kimun.rdf.interface.shapes :as rdf-shapes]
            [kimun.pkg.interface.resolver :as pkg-resolver]
            [kimun.ops.pkg :as ops-pkg]
            [kimun.ops.sdk.graph :as sdk-graph]
            [kimun.ops.sdk.rdf :as sdk-rdf]
            [kimun.ops.sdk.corpus :as sdk-corpus]
            [kimun.ops.sdk.scxml :as sdk-scxml]
            [kimun.ops.sdk.types :as sdk-types]
            [kimun.ops.sdk.catalog :as sdk-catalog]
            [kimun.ops.sdk.files :as sdk-files]
            [kimun.ops.sdk.grep :as sdk-grep]
            [kimun.ops.grammar :as grammar]
            [kimun.ops.activity :as activity]
            [kimun.ops.edit :as edit-ops]))

(def contributions-file
  "The contribution log of a project: proposals and every decision about them, in
   order (`kimun.kernel.action.contributions`); versioned with the project."
  "kimun/contributions.edn")

(def default-contributions-target
  "Where an accepted model contribution is declared unless `:to` says otherwise."
  "kimun/contributions.clj")

(def default-corrections-target
  "Where `correct!` writes `(correction prop:<id> ...)` unless `:to` says otherwise."
  "kimun/corrections.clj")

(defn session-executor
  "The `kimun.kernel.ports.exec/Executor` of `session`: runs a hook's `:run`
   function, evaluated by the session's isolated sci when its `def-hook` was
   read (`kimun.lib.session.session/hook-fn`), on the ctx it is given (binding
   `*shape-violations-fn*` when supplied). Raises `:action/no-code` when the
   session holds no code for the hook."
  ([session] (session-executor session nil))
  ([session shape-fn]
   (reify exec/Executor
     (execute [_ hook ctx]
       (let [f (session/hook-fn session (:name hook))]
         (when-not (fn? f)
           (err/raise :action/no-code (str "no code loaded for hook `" (:name hook) "`") {:hook (:name hook)}))
         (session/with-shape-violations-fn shape-fn (fn [] (f ctx))))))))

(defn- anchor-fingerprint
  "`(fn [anchor-node] hash-or-nil)` over `read-now`: the hash anchoring gives
   now of the part an `(at ...)` node names (`kimun.kernel.anchoring.declared/states`),
   nil when it does not resolve. The fingerprint of what an `:observe` hook
   observes."
  [read-now]
  (fn [node]
    (let [row (first (declared-anchors/states
                      host/host
                      [{:id "observe" :r "observe" :at {:file "observe" :line 0}
                        :a node :b {:term "observe"}}]
                      {:read-now read-now :languages languages/default}))]
      (when (#{:resolved :anchored} (:status row))
        (:hash row)))))

(defn- hook-shape-violations
  "Validates SHACL `shape-name` against the live `session` overlaid with the
   pending `:subject`/`:text` of a `:before-write` event `hctx`."
  [root session]
  (let [read-base (sdk-files/project-reader root)]
    (fn [hctx shape-name]
      (let [raw-subj (:subject hctx)
            subj (when (string? raw-subj) (authoring/normalize-rel-path raw-subj))
            txt (:text hctx)
            overlaid (fn [rel]
                       (if (and subj (= rel subj) (string? txt))
                         txt
                         (read-base rel)))
            target-db (if (and subj
                               (str/starts-with? subj "kimun/")
                               (str/ends-with? subj ".clj")
                               (string? txt))
                        (let [base-srcs (remove #(= subj (:file %)) (sdk-files/project-sources root))
                              srcs (vec (sort-by :file (conj base-srcs {:file subj :text txt})))
                              s (session/open {:root (str root) :sources srcs})]
                          (:db (session/snapshot s)))
                        (:db (session/snapshot session)))]
        (:results (rdf-shapes/validate-shapes
                   host/host
                   target-db
                   (rdf-process/engine)
                   {:shape (when shape-name (str shape-name))
                    :read-now overlaid
                    :grammar-db (grammar/grammar-db)}))))))

(defn- hook-opts
  "The options `kimun.kernel.action.hooks/run!` gets from the SDK over `session`
   and the project at `root`: its executor (with `shape-violations`), the host
   and the fingerprint of an observed anchor."
  [session root]
  {:execute (session-executor session (hook-shape-violations root session))
   :host host/host
   :fingerprint (anchor-fingerprint (sdk-files/project-reader root))})

(defn- invoke-reload!
  "Invokes `reload-fn` passing `paths` when it accepts 1-arity, falling back to
   0-arity `(reload-fn)` for legacy callers."
  [reload-fn paths]
  (when reload-fn
    (try
      (reload-fn paths)
      (catch clojure.lang.ArityException _
        (reload-fn)))))

(defn- after-activity-fn
  "The `:after-activity` hook firing of the funnel over `session` at `root`:
   runs the session's `:after-activity` hooks (subject = the activity id)
   through `hook-opts` and transacts what they calculated/observed/proposed."
  [session root]
  (when session
    (fn [act]
      (let [db (:db (session/snapshot session))
            results (mapv (fn [hook]
                            (hooks/run! db hook {:type :after-activity :subject (:id act)}
                                        (hook-opts session root)))
                          (hooks/select db :after-activity))]
        (when-let [ops (seq (hooks/session-ops results))]
          (session/transact! session ops))
        results))))

(defn- funnel-opts
  "The `record-write!` opts of a guarded save: provenance meta plus the
   session (prov mirror), its `:after-activity` firing and external roots."
  [session root meta]
  (cond-> {:op (or (:op meta) :write)
           :session session
           :after-activity-fn (after-activity-fn session root)}
    (:actor meta) (assoc :actor (:actor meta))
    (:reason meta) (assoc :reason (:reason meta))
    (:group meta) (assoc :group (:group meta))
    (:external-roots meta) (assoc :external-roots (:external-roots meta))))

(defn- content-of-entry
  "The text an external-roots funnel entry writes: its `:content`, or its
   `:blocks` recomposed (`authoring/recompose-document`)."
  [entry]
  (cond
    (string? (:content entry)) (:content entry)
    (bytes? (:content entry)) (:content entry)
    (sequential? (:blocks entry)) (authoring/recompose-document (authoring/classify-kind (str (:path entry))) (:blocks entry))
    :else (err/raise :author/invalid-body "save requires string :content or sequential :blocks" {:path (str (:path entry))})))

(defn- guarded-save!
  "`kimun.lib.declare.authoring/save-document!` of `body` to `rel` with the
   `:before-write` hooks of `session` as its `:guard` (after the declarations
   check; a rejection raises `:action/rejected` and nothing is written), then
   `reload-fn` (when given), then what those hooks calculated, observed or
   proposed added to the session. The write itself goes through the activity
   funnel (`kimun.ops.activity/record-write!`): the answer gains `:activity`,
   and a path outside the root goes through the funnel onto a declared
   external root (`:write/outside-roots` otherwise, nothing written)."
  ([session reload-fn root rel body] (guarded-save! session reload-fn root rel body {}))
  ([session reload-fn root rel body meta]
   (if (activity/outside-project? root rel {:external-roots (:external-roots meta)})
     (let [content (content-of-entry (assoc body :path rel))
           res (activity/record-write! root [{:path rel :content content :expected-hash (:expected-hash body)}]
                                         (funnel-opts session root meta))]
       {:path (get-in res [:activity :entries 0 :path] (str rel))
        :kind (authoring/classify-kind (str rel))
        :bytes (count (.getBytes (str content) "UTF-8"))
        :line-count (count (str/split-lines (str content)))
        :merged false
        :activity (:activity res)})
     (let [sink (atom [])
           guard (fn [rel' text]
                   (let [db (:db (session/snapshot session))]
                     (when (seq (hooks/select db :before-write))
                       (swap! sink into (hooks/guard-write! db rel' text (hook-opts session root))))))
           res (activity/record-write!
                root [{:path rel}]
                (assoc (funnel-opts session root meta)
                       :write-fn (fn [_prepared]
                                   (let [r (authoring/save-document! root rel (cond-> (assoc body :locked-sources (delay (sdk-files/locked-sources root)))
                                                                               session (assoc :guard guard)))]
                                     (invoke-reload! reload-fn [(:path r)])
                                     (when-let [ops (seq (hooks/session-ops @sink))]
                                       (session/transact! session ops))
                                     r))))]
       res))))

(defn- guarded-save-many!
  "Atomically saves multiple document `entries` through `authoring/save-documents!`,
   running `:before-write` hooks on every pending file before any disk mutation,
   then reloading, transacting hook session ops, and recording the activity
   through the funnel (which also mirrors it as `prov:Activity`)."
  [session reload-fn root entries {:keys [actor reason group op timeout-ms lock-path external-roots]}]
  (let [meta {:op (or op :save-many!) :actor actor :reason reason :group group :external-roots external-roots}]
    (if (some #(activity/outside-project? root (:path %) {:external-roots external-roots}) entries)
      (let [res (activity/record-write!
                 root (mapv (fn [e]
                              (cond-> {:path (:path e) :expected-hash (:expected-hash e)}
                                (:delete? e) (assoc :delete? true)
                                (not (:delete? e)) (assoc :content (content-of-entry e))))
                            entries)
                 (funnel-opts session root meta))]
        (assoc res :ok true :files (mapv (fn [e] {:path (str (:path e))}) entries)))
      (let [sink (atom [])
            guard (when session
                    (fn [rel' text]
                      (let [db (:db (session/snapshot session))]
                        (when (seq (hooks/select db :before-write))
                          (swap! sink into (hooks/guard-write! db rel' text (hook-opts session root)))))))
            res (activity/record-write!
                 root (mapv #(select-keys % [:path]) entries)
                 (assoc (funnel-opts session root meta)
                        :write-fn (fn [_prepared]
                                    (let [r (authoring/save-documents! root entries (cond-> {:locked-sources (delay (sdk-files/locked-sources root))}
                                                                                      guard (assoc :guard guard)
                                                                                      timeout-ms (assoc :timeout-ms timeout-ms)
                                                                                      lock-path (assoc :lock-path lock-path)))]
                                      (invoke-reload! reload-fn (mapv :path (:files r)))
                                      (when (and session (seq @sink))
                                        (when-let [ops (seq (hooks/session-ops @sink))]
                                          (session/transact! session ops)))
                                      r))))]
        res))))

(defn- read-all-propositions
  "Evaluates project declarations and optional `(reading ...)` assertions for
   `anchors`, `preview`, and `generate!`, reusing optional `:eval-cache` and
   `:reading-mem-cache` atoms when provided."
  ([root] (read-all-propositions root {}))
  ([root cache-opts]
   (let [sources (sdk-files/project-sources root)]
     (if (empty? sources)
       {:results [] :propositions [] :recipes [] :reading-errors [] :paths (sdk-files/repo-file-list root)}
       (let [eval-opts {:eval-cache (or (:eval-cache cache-opts) declare/eval-cache*)}
             results (declare/read-project host/host sources eval-opts)
             declared (vec (mapcat :propositions results))
             rs (declare/readers results)
             recs (declare/recipes results)
             all-ps (sdk-files/repo-file-list root)]
         (if (empty? rs)
           {:results results :propositions declared :recipes recs :reading-errors [] :paths all-ps}
           (let [gen-paths (into #{} (map :path) recs)
                 rcache (reading-cache/open-cache root sources
                                                  (cond-> {}
                                                    (:reading-mem-cache cache-opts) (assoc :mem-cache (:reading-mem-cache cache-opts))))
                 {:keys [emitted errors]} (reading/run rs all-ps {:read-now (sdk-files/project-reader root)
                                                                  :exclude gen-paths
                                                                  :cache (:cache-opt rcache)})]
             ((:flush! rcache))
             {:results results
              :propositions (reading/combine declared emitted)
              :recipes recs
              :reading-errors errors
              :paths (vec (remove gen-paths all-ps))})))))))

(defn- with-certainty
  "Annotates the answer `vd` of `views/view-data` with the certainty map `cert`
   (`support/certainty`): every node with supports carries `:certainty` and
   `:looked` the certainty of the zone over the nodes, `{:firm n :moved n :loose
   n :none n}` (principle 7)."
  [vd cert]
  (-> vd
      (update :looked assoc :certainty (support/zone cert (map :id (:nodes vd))))
      (update :nodes (fn [nodes]
                       (mapv (fn [n] (cond-> n (get cert (:id n)) (assoc :certainty (get cert (:id n)))))
                             nodes)))))

(defn- seen-baseline
  "The commit Sostén compares the anchors with, the same one `declare anchors` uses
   without `--since`: the pointer of `stores seen` (`<root>/.kimun/seen.edn` of a
   store; a damaged one is `git/bad-pointer`, never ignored), else HEAD; nil when
   `root` is not a git repository or has no commits (then nothing is compared)."
  [root]
  (let [store-dir (str (fs/path root ".kimun"))]
    (or (seen/read-pointer store-dir root)
        (try (git/repo-head root)
             (catch clojure.lang.ExceptionInfo e
               (if (#{:git/not-a-repository :git/no-commits} (:type (ex-data e))) nil (throw e)))))))

(defn- support-rows
  "The anchor rows of `propositions` as Sostén measures them (`support/compared-rows`):
   resolved now and compared with `seen-baseline`."
  [root read-now propositions]
  (let [now (declared-anchors/states host/host propositions {:read-now read-now :languages languages/default})
        sha (seen-baseline root)
        cmp (when sha
              (declared-anchors/states host/host propositions
                                       {:read-now read-now
                                        :languages languages/default
                                        :read-then #(git/show root sha %)
                                        :changed (-> (into #{} (mapcat (juxt :path :from))
                                                           (remove nil? (git/changed-since root sha [".kimun"])))
                                                     (disj nil))}))]
    (support/compared-rows propositions now cmp)))

(defn anchor-standing
  "The Sostén rows of `propositions` (resolved now, compared with the seen
   baseline, standing after re-anchoring) that `(certainty)` and
   `(consequences)` measure, for propositions a caller already holds (the
   tolerant session of `kimun doctor`)."
  [root propositions]
  (support/standing propositions (support-rows root (sdk-files/project-reader root) propositions)))

(defn- default-decl-context
  "Infers a declaration `(ns ...)` name from relative path under `kimun/`."
  [rel-path]
  (let [stem (-> rel-path
                 (str/replace #"^kimun/" "kimun.")
                 (str/replace #"\.clj$" "")
                 (str/replace "/" ".")
                 (str/replace "_" "-"))]
    (if (str/blank? stem) "kimun.declared" stem)))

(defn- authored
  "`form-str` preceded by the metadata `^{:by by :at <now-iso>}` (plus the
   `:reason`/`:replaces` of `note` when given) when `by` is given (it must be a
   non-blank string, else `:cli/usage`); `form-str` itself otherwise."
  ([form-str by] (authored form-str by nil))
  ([form-str by note]
   (cond
     (nil? by) form-str
     (and (string? by) (not (str/blank? by))) (declare/authored form-str by (author/now-iso) note)
     :else (err/raise :cli/usage (str ":by must be a non-blank string (the author), got " (pr-str by)) {:by by}))))

(defn- ns-form-span
  "`[form end]` of the first form of the declaration `text` (of `rel`, for
   messages), which must be `(ns name ...)`: the form read and the offset just
   after its closing paren; else `:declare/ns-clauses`."
  [rel text]
  (let [rdr (reader-types/indexing-push-back-reader text)
        form (err/rescue-any (fn [_] nil) (tools-reader/read {:eof nil :read-cond :allow} rdr))
        line (reader-types/get-line-number rdr)
        col (reader-types/get-column-number rdr)]
    (when-not (and (seq? form) (= 'ns (first form)) (symbol? (second form)))
      (err/raise :declare/ns-clauses (str rel ": the first form must be (ns context.name)") {:file rel :line 1}))
    [form (+ (reduce + (map #(inc (count %)) (take (dec line) (str/split text #"\n" -1)))) (dec col))]))

(defn- file-context
  "The context (`ns` name) of the declaration file `rel` whose text is `text`,
   or the one `default-decl-context` gives it when it does not exist yet (nil)."
  [rel text]
  (if (some? text)
    (str (second (first (ns-form-span rel text))))
    (default-decl-context rel)))

(defn- with-require
  "The declaration `text` of `rel` with `(:require [ctx])` added at the end of its
   `ns` form, unless that context is the file's own or is already required."
  [text rel ctx]
  (let [[form end] (ns-form-span rel text)
        own (str (second form))
        required (into #{} (for [c (drop 2 form)
                                 :when (and (seq? c) (= :require (first c)))
                                 spec (rest c)]
                             (str (if (vector? spec) (first spec) spec))))]
    (if (or (= own (str ctx)) (contains? required (str ctx)))
      text
      (str (subs text 0 (dec end)) " (:require [" ctx "])" (subs text (dec end))))))

(def ^:private decl-graph-cache*
  "Per-root cache of declaration dependency graphs `{root {:stats :graph}}`
   so `declare-add!` validates locally without re-reading sibling `.clj` files."
  (atom {}))

(defn- kimun-decl-stats
  "Returns `{:stats {rel [mtime-ms size]} :paths {rel abs-path}}` for all
   `*.clj` under `<root>/kimun/` plus pinned `kimun.lock.edn` `.clj` entries."
  [root]
  (let [local-entries (for [rel (sdk-files/kimun-files root)
                            :let [p (fs/path root rel)]]
                        [rel p [(fs/file-time->millis (fs/last-modified-time p)) (fs/size p)]])
        locked-entries (for [{:keys [abs rel]} (pkg-resolver/locked-clj-entries root)
                             :when (fs/regular-file? abs)]
                         [rel abs [(fs/file-time->millis (fs/last-modified-time abs)) (fs/size abs)]])
        all (concat local-entries locked-entries)]
    {:stats (into {} (map (fn [[rel _ st]] [rel st])) all)
     :paths (into {} (map (fn [[rel p _]] [rel p])) all)}))

(defn- sdk-decl-graph!
  "Returns an up-to-date declaration graph for `root` from `decl-graph-cache*`."
  [root]
  (let [rkey (str root)
        {:keys [stats paths]} (kimun-decl-stats root)
        cur-stats stats
        cached (get @decl-graph-cache* rkey)]
    (if (and cached (= cur-stats (:stats cached)))
      {:graph (:graph cached) :stats cur-stats}
      (let [old-g (:graph cached)
            old-stats (:stats cached)
            changed (when old-g
                      (vec (for [[rel st] cur-stats :when (not= st (get old-stats rel))] rel)))
            deleted (when old-g
                      (vec (remove #(contains? cur-stats %) (keys old-stats))))
            build-all (fn []
                        (let [srcs (mapv (fn [f] {:file f :text (slurp (str (get paths f)))}) (keys cur-stats))]
                          (declare/build-decl-graph host/host srcs {:eval-cache declare/eval-cache*})))
            g (if (and old-g (empty? deleted) (<= (count changed) 2))
                (try
                  (reduce (fn [ga rel]
                            (:graph (declare/validate-file-in-graph
                                     host/host ga rel (slurp (str (get paths rel)))
                                     {:eval-cache declare/eval-cache*})))
                          old-g
                          (sort changed))
                  (catch Throwable _
                    (build-all)))
                (build-all))]
        (swap! decl-graph-cache*
               (fn [m]
                 (let [m' (if (>= (count m) 32) (dissoc m (first (keys m))) m)]
                   (assoc m' rkey {:stats cur-stats :graph g}))))
        {:graph g :stats cur-stats}))))

(defn- add-declaration!
  "Validates and atomically appends Clojure form string/data to `to-file` under
   `<root>/kimun/*.clj`, reloading `session` afterward. A missing `to-file` is
   created with an `(ns ...)` named after its path (or `:context`). With
   `:expected-hash` and `to-file` changed on disk since (docs/v2/principios.md,
   \"Editar\"), adding is still only appending: the file is read again and the
   form appended to what it holds now, keeping the other changes, and the
   answer says `:merged true`; if the current file no longer reads, that
   `declare/*` error propagates and nothing is written. With `:by` the form is written after the metadata
   `^{:by by :at <now>}` (principle 6: what an entry writes says who wrote it),
   plus `:reason` and `:replaces` when given (principle 7, `reanchor!`);
   without it, as given; a `:probability` (a model's) is written in that metadata
   too. With `:require-context` (a context name) the `ns` form of `to-file` is
   made to require it when it does not (`with-require`), so a relation of another
   context can be used there. The answer's `:content-hash` is the hash of `to-file`
   after the call (nil if it still does not exist), so a second write can chain
   on it."
  [root session reload-fn to-file form {:keys [context expected-hash by actor reason group replaces probability require-context op ns-docstring]}]
  (let [{:keys [abs rel]} (authoring/safe-project-path root to-file {:must-exist? false})
        stale? (boolean (and (some? expected-hash)
                             (not= (str expected-hash) (write-seen/file-hash abs))))
        _ (when-not (and (str/ends-with? rel ".clj") (str/starts-with? rel "kimun/"))
            (err/raise :declare/bad-target
                       "declaration target must be a *.clj file under kimun/"
                       {:to rel}))
        bare (str/trim (if (string? form) form (pr-str form)))
        _ (when (str/blank? bare)
            (err/raise :cli/usage "declaration form must not be blank" {:to rel}))
        by (or by actor)
        form-str (authored bare by (not-empty (into {} (filter (comp some? val)) {:reason reason :replaces replaces :probability probability})))
        n (declare/count-forms form-str "FORM")
        _ (when-not (= 1 n)
            (err/raise :cli/usage (str "declaration expects 1 form, got " n) {:forms n}))
        exists? (fs/regular-file? abs)
        ctx-name (or (when (and (string? context) (not (str/blank? context))) context)
                     (when-not exists? (default-decl-context rel)))
        {:keys [graph stats]} (sdk-decl-graph! root)
        current (cond-> (if exists? (slurp (str abs))
                            (if (and (string? ns-docstring) (not (str/blank? ns-docstring)))
                              (str "(ns " ctx-name " " (pr-str ns-docstring) ")\n")
                              (str "(ns " ctx-name ")\n")))
                  require-context (with-require rel require-context))
        appended (str current (if (or (str/blank? current) (str/ends-with? current "\n")) "" "\n") form-str "\n")
        graph-res (declare/validate-file-in-graph host/host graph rel appended {:eval-cache declare/eval-cache*})
        before (:before graph-res)
        after (:after graph-res)
        updated-graph (:graph graph-res)
        prev-ids (into #{} (map :id) (:propositions before))
        prev-rels (set (keys (:relations before)))
        new-props (vec (remove #(contains? prev-ids (:id %)) (:propositions after)))
        new-rels (vec (sort (remove prev-rels (keys (:relations after)))))
        added? (boolean (or (seq new-props) (seq new-rels)))
        leaf-inc? (boolean
                   (and added?
                        session
                        exists?
                        (= #{rel} (:affected-files graph-res))
                        (let [db (:db (session/snapshot session))]
                          (and (empty? (hooks/select db :before-write))
                               (not-any? #(= :calculated (:how %)) (:propositions db))))
                        (empty? (:readings after))
                        (empty? (:projections after))
                        (empty? (:hooks after))
                        (empty? (:commands after))
                        (empty? (:plugins after))
                        (empty? (:views after))
                        (empty? (:types after))
                        (empty? (:generated after))
                        (nil? (:store-namespace after))
                        (empty? (:store-links after))
                        (empty? (get-in updated-graph [:rev-adj (symbol (:context after))]))))]
    (let [saved-activity (atom nil)]
      (when added?
        (reset! saved-activity
                (if leaf-inc?
        (let [ctx-str (:context after)
              rel-ops (mapv (fn [r-name]
                              (let [spec (get-in after [:relations r-name])]
                                {:op :def-relation
                                 :relation r-name
                                 :doc (:doc spec)
                                 :kind (or (:kind spec) :property)
                                 :context ctx-str
                                 :at {:file rel :line 1}
                                 :how (:how spec)
                                 :by (:by spec)}))
                            new-rels)
              prop-ops (mapv (fn [p]
                               (cond-> {:op :assert
                                        :r (:r p)
                                        :a (:a p)
                                        :b (:b p)
                                        :context (:context p)
                                        :at (:at p)
                                        :how (:how p)
                                        :by (:by p)}
                                 (:reason p) (assoc :reason (:reason p))
                                 (:replaces p) (assoc :replaces (:replaces p))
                                 (some? (:probability p)) (assoc :probability (:probability p))))
                             new-props)]
          (let [saved (guarded-save! session nil root rel {:content appended :declarations-checked true}
                                     {:op (or op :declare-add!) :actor by :reason reason :group group})]
            (session/transact! session (into rel-ops prop-ops))
            saved))
        (guarded-save! session reload-fn root rel {:content appended :declarations-checked true}
                       {:op (or op :declare-add!) :actor by :reason reason :group group})))
      (let [new-st [(fs/file-time->millis (fs/last-modified-time abs)) (fs/size abs)]]
        (swap! decl-graph-cache* assoc (str root)
               {:stats (assoc stats rel new-st)
                :graph updated-graph})))
    {:root (str root)
     :file rel
     :added added?
     :activity (:activity @saved-activity)
     :merged stale?
     :form form-str
     :propositions new-props
     :relations new-rels
     :content-hash (write-seen/file-hash abs)
     :summary (db/summary (:db (session/snapshot session)))})))

(def ^:private origin-of
  "Where the thing a reference kind names lives (docs/v2/drafts/diseno-vistas-y-grafo.md §3.1)."
  {:term :own :proposition :own :relation :own :view :own
   :anchor :source :doc :source :files :source
   :generated :generated})

(def ^:private views-of
  "The views where a reference kind can be opened."
  {:doc ["graph" "document" "ide"]
   :anchor ["graph" "document" "ide"]
   :generated ["graph" "document"]})

(defn- vocab-prefixes
  "Set of compiled vocabulary prefix strings listed in `kimun/vocab/sources.edn`."
  []
  (if-let [u (io/resource "kimun/vocab/sources.edn")]
    (into #{} (map name) (keys (edn/read-string (slurp u))))
    #{}))

(defn- short-vocab-ref
  "Formats internal `vocab.<p>/<name>` as `<p>:<name>` when appropriate."
  [term-str]
  (if (and (string? term-str) (str/starts-with? term-str "vocab."))
    (let [i (str/index-of term-str "/")]
      (if i
        (str (subs term-str 6 i) ":" (subs term-str (inc i)))
        term-str))
    term-str))

(defn- skos-matches
  "Finds `vocab.skos/exactMatch` and `vocab.skos/closeMatch` links across `dbs`
   touching any term in `target-names` (in either direction)."
  [dbs target-names]
  (let [match-rels {"vocab.skos/exactMatch" "skos:exactMatch"
                    "vocab.skos/closeMatch" "skos:closeMatch"}]
    (->> (mapcat :propositions dbs)
         (keep (fn [{:keys [r a b]}]
                 (when-let [rel-str (get match-rels r)]
                   (let [ta (when (map? a) (:term a))
                         tb (when (map? b) (:term b))]
                     (cond
                       (contains? target-names ta) {:ref (short-vocab-ref (str tb)) :relation rel-str}
                       (contains? target-names tb) {:ref (short-vocab-ref (str ta)) :relation rel-str}
                       :else nil)))))
         distinct
         (sort-by (juxt :relation :ref))
         vec)))

(defn- canonical-for
  "Canonical short name of `target` from itself or its SKOS `canon:` matches."
  [target matches]
  (if (and (string? target) (str/starts-with? target "vocab.canon/"))
    (subs target 12)
    (some (fn [{:keys [ref]}]
            (when (str/starts-with? (str ref) "canon:")
              (subs ref 6)))
          matches)))

(defn resolve-reference
  "Resolves reference `r` (string or `kimun.kernel.base.ref` map) against `db`.
   `ctx` supplies `:file?`, `:members`, `:generated-paths`, `:anchor-state`, and
   optional `:load-vocab-db` `(fn [prefixes] read-only-vocab-db)`. Supports
   `ns:nombre` cross-store references (`store-namespace`, `store-link`,
   `vocab.<p>`, `canon`) with SKOS `:matches` and `:canonical`. A local term
   that names a `def-projection` exists and carries its `:projection` and
   `:class`, whatever dialect its name is written in. A concept's members are
   asked with the `members-under` op, not computed here (it walks the graph)."
  [db {:keys [file? members generated-paths anchor-state load-vocab-db]} r]
  (let [m (ref/parse (if (string? r) r (ref/render r)))
        k (:kind m)
        s (ref/render m)
        ns-str (:ns m)
        [vdb target external-link?]
        (if (and (= :term k) (some? ns-str))
          (let [own-sn (db/store-namespace db)
                links (db/store-links db)
                vpfxs (vocab-prefixes)
                nm (:name m)]
            (cond
              (= ns-str (:prefix own-sn))
              [nil nm false]

              (= ns-str "canon")
              [(when (and load-vocab-db (not (contains? (db/contexts db) "vocab.canon")))
                 (load-vocab-db ["canon"]))
               (str "vocab.canon/" nm)
               false]

              (contains? vpfxs ns-str)
              [(when (and load-vocab-db
                          (or (not (contains? (db/contexts db) (str "vocab." ns-str)))
                              (not (contains? (db/contexts db) "vocab.canon"))))
                 (load-vocab-db [ns-str "canon"]))
               (str "vocab." ns-str "/" nm)
               false]

              (contains? links ns-str)
              [nil (str ns-str ":" nm) (get links ns-str)]

              :else
              (err/raise :ref/unknown-namespace
                         (str "unknown namespace `" ns-str "` in reference " (pr-str s))
                         {:ref s :ns ns-str})))
          [nil (:name m) false])
        dbs (cond-> [db] vdb (conj vdb))
        bindings (vals (:type-bindings db))
        node-key (if (= :doc k) (str "at:" (:path m)) s)]
    (if external-link?
      (let [link-iri (str (:iri external-link?) (:name m))
            matches (skos-matches dbs #{target link-iri})
            exists? (boolean (seq matches))
            canon-name (canonical-for target matches)]
        (cond-> {:ref s
                 :kind :term
                 :ns ns-str
                 :label (ref/label m)
                 :origin :external
                 :exists exists?
                 :types []
                 :views ["graph"]
                 :matches matches}
          canon-name (assoc :canonical canon-name)))
      (let [term-exists? (fn [n]
                           (or (contains? (:projections db) n)
                               (some (fn [d]
                                       (or (contains? (db/types d) n)
                                           (contains? (db/relations d) n)
                                           (some #(= n (:type %)) (vals (:type-bindings d)))
                                           (some #(and (= n (:term %)) (not (:implicit %))) (db/terms d))))
                                     dbs)))
            exists? (case k
                      :term (term-exists? target)
                      (:anchor :doc) (file? (:path m))
                      :files (boolean (seq (members (:pattern m))))
                      :generated (contains? (set (generated-paths)) (:path m))
                      :proposition (contains? (:prop-index db) (:id m))
                      :relation (let [n (:name m)]
                                  (some #(or (= n %) (str/ends-with? % (str "/" n)))
                                        (keys (db/relations db))))
                      :view (contains? (:views db) (:name m)))]
        (when-not exists?
          (err/raise :ref/unknown (str "reference " (pr-str s) " names nothing in this project")
                     {:ref s :kind k}))
        (let [matches (when (= :term k) (skos-matches dbs #{target}))
              canon-name (when (= :term k) (canonical-for target matches))
              proj (when (= :term k) (get-in db [:projections target]))]
          (cond-> {:ref s
                   :kind k
                   :label (ref/label m)
                   :origin (origin-of k)
                   :exists true
                   :types (if (= :view k)
                            []
                            (vec (sort (distinct (keep #(when (or (= node-key (ref/node-id (:target %)))
                                                                  (and (= :term k) (= target (ref/node-id (:target %)))))
                                                          (:type %))
                                                       bindings)))))
                   :views (get views-of k ["graph"])}
            (some? ns-str) (assoc :ns ns-str)
            (seq matches) (assoc :matches matches)
            canon-name (assoc :canonical canon-name)
            proj (assoc :projection (:name proj) :class (str (get-in proj [:spec :class])))
            (= :anchor k) (assoc :status (support/anchor-status (anchor-state (:path m) (:locator m))))
            (= :doc k) (assoc :generated (contains? (set (generated-paths)) (:path m)))
            (= :view k) (assoc :doc (get-in db [:views (:name m) :doc]))
            (= :proposition k) (merge (select-keys (nth (:propositions db) (get-in db [:prop-index (:id m)]))
                                                   [:how :by]))))))))

;; ------------------------------------------ graph analysis and text links
;; The FALTA operations of taxonomia-vs-kimun.md that kimun already had as
;; libraries (`kimun.lib.analysis.analysis`, `kimun.lib.links`).

(defn- node-has-anchor-on?
  "True when proposition node `node` (or any element inside a collection node)
   is an `:anchor` referencing normalized path `norm`."
  [norm node]
  (cond
    (map? node)
    (when-let [ap (get-in node [:anchor :path])]
      (= norm (authoring/normalize-rel-path ap)))

    (vector? node)
    (boolean (some #(node-has-anchor-on? norm %) node))

    :else false))

(defn- has-anchor-on?
  "True when any proposition in `db` holds an `:anchor` pointing at `norm`."
  [db norm]
  (boolean (some (fn [p]
                   (or (node-has-anchor-on? norm (:a p))
                       (node-has-anchor-on? norm (:b p))))
                 (:propositions db))))

(defn make-sdk-fns
  "Constructs the symbol -> function map injected as `:extra-fns` into
   `kimun.lib.session.session/open`. Enforces path confinement and blocks mutating
   calls when `allow-writes?` is false."
  [{:keys [root session-box allow-writes? reload-fn contributors cache-opts external-roots]}]
(let [reload-fn (when reload-fn
                    (fn [& args]
                      (let [r (apply reload-fn args)]
                        (when @session-box
                          (activity/rebuild-mirror! root @session-box))
                        r)))
        ensure-writable! (fn [op]
                           (when-not allow-writes?
                             (err/raise :eval/read-only
                                        (str "`" op "` is blocked in --read-only mode")
                                        {:op op})))
        read-now (sdk-files/project-reader root)
        current-db #(:db (session/snapshot @session-box))
        file-exists? (fn [p]
                       (boolean (err/rescue-any (fn [_] false)
                                            (:abs (authoring/safe-project-path root p {:must-exist? true})))))
        ;; A row whose proposition another one :replaces (reanchor!) says so.
        mark-replaced (fn [propositions rows]
                        (let [gone (support/replaced-ids propositions)]
                          (mapv #(cond-> % (contains? gone (:proposition %)) (assoc :replaced true)) rows)))
        anchors-fn (fn
                     ([] (let [{:keys [propositions]} (read-all-propositions root cache-opts)]
                           (mark-replaced propositions (declared-anchors/states host/host propositions {:read-now read-now :languages languages/default}))))
                     ([opts]
                      (let [{:keys [path since]} opts
                            {:keys [propositions]} (read-all-propositions root cache-opts)
                            sha (when (and (string? since) (not (str/blank? since)))
                                  (git/resolve-commit root since))
                            changed (when sha
                                      (-> (into #{} (mapcat (juxt :path :from))
                                                (remove nil? (git/changed-since root sha [".kimun"])))
                                          (disj nil)))
                            rows (mark-replaced propositions
                                                (declared-anchors/states host/host propositions
                                                                         {:read-now read-now
                                                                          :languages languages/default
                                                                          :read-then (when sha #(git/show root sha %))
                                                                          :changed changed}))]
                        (if (and (string? path) (not (str/blank? path)))
                          (let [norm (authoring/normalize-rel-path path)]
                            (filterv #(= norm (authoring/normalize-rel-path (get-in % [:anchor :path]))) rows))
                          rows))))
        run-generate! (fn [check]
                        (when-not check (ensure-writable! "generate!"))
                        (let [{:keys [recipes propositions paths]} (read-all-propositions root cache-opts)
                              ask-ctx {:propositions propositions :paths paths :read-now read-now}
                              _ (doseq [r recipes]
                                  (when-let [why (generate/forbidden (:path r))]
                                    (err/raise :declare/bad-generated why {:path (:path r)})))
                              texts (generate/run host/host recipes ask-ctx {})]
                          (if check
                            (mapv (fn [{:keys [path text]}]
                                    (let [old (read-now path)]
                                      {:path path
                                       :status (cond (nil? old) :missing (= old text) :same :else :differs)}))
                                  texts)
                            (if (seq texts)
                              (:files (guarded-save-many! @session-box nil root
                                                          (mapv (fn [{:keys [path text]}]
                                                                  {:path path :content text})
                                                                texts)
                                                          {:actor "kimun/generate" :op :generate!}))
                              []))))
        decompose-fn (fn [rel-path]
                       (let [db (current-db)
                             norm (authoring/normalize-rel-path rel-path)
                             ;; The reader shows the anchors as Sostén measures them; skip scanning when db holds no anchor on norm.
                             ancs (if (has-anchor-on? db norm)
                                    (let [ps (:propositions (read-all-propositions root cache-opts))]
                                      (filterv #(= norm (authoring/normalize-rel-path (get-in % [:anchor :path])))
                                               (mark-replaced ps (support-rows root read-now ps))))
                                    [])
                             t-res (:results (typing/validate host/host db {:read-now read-now}))]
                         (authoring/decompose-document host/host root db ancs t-res norm)))
        ;; Sostén reads the declarations as written (with :reason/:replaces) and the
        ;; anchors as they are now; nothing is kept between calls.
        support-input (fn []
                        (let [ps (:propositions (read-all-propositions root cache-opts))]
                          [ps (support/standing ps (support-rows root read-now ps))]))
        save! (fn [op rel-path body opts]
                (ensure-writable! op)
                (let [res (guarded-save! @session-box reload-fn root rel-path
                                         (assoc body
                                                :expected-hash (:expected-hash opts)
                                                :base (:base opts))
                                         {:op (keyword op)
                                          :actor (:actor opts)
                                          :reason (:reason opts)
                                          :group (:group opts)
                                          :external-roots (or (:external-roots opts) external-roots)})]
                  (assoc res :written true :document (when-not (activity/outside-project? root (:path res) {:external-roots external-roots})
                                                       (decompose-fn (:path res))))))
        write-file! (fn [rel-path content opts]
                      (save! "write-file!" rel-path {:content content} opts))
        save-blocks! (fn [rel-path blocks opts]
                       (save! "save-blocks!" rel-path {:blocks blocks} opts))
        edit-file! (fn [rel-path edits opts]
                     (ensure-writable! "edit-file!")
                     (let [opts (or opts {})
                           expected (:expected-hash opts)]
                       (when (str/blank? (str expected))
                         (err/raise :edit/expected-hash-required
                                    "edit-file! requires :expected-hash (the :content-hash read before editing)"
                                    {:path (str rel-path)}))
                       (let [{:keys [abs path]} (activity/resolve-entry root {:path rel-path}
                                                                      {:external-roots (or (:external-roots opts) external-roots)})
                             _ (when-not (fs/regular-file? abs)
                                 (err/raise :edit/missing (str "no such file: " path) {:path path}))
                             content (slurp (str abs))
                             actual (write-seen/content-hash (.getBytes ^String content "UTF-8"))]
                         (when-not (= (str expected) actual)
                           (err/raise :authoring/conflict
                                      (str "file changed on disk since it was read: " path)
                                      {:path path :expected (str expected) :actual actual}))
                         (let [{:keys [text matchers replacements diff]}
                               (edit-ops/apply-edits content edits {:path (str path)})
                               res (save! "edit-file!" rel-path {:content text} opts)]
                           (assoc res :matchers matchers :replacements replacements :diff diff)))))
        str-key (fn [k] (if (keyword? k) (name k) (str k)))
        projection-report-fn
        (fn [proj-name]
          (let [db (current-db)
                projs (db/projections db)
                target (when proj-name
                         (let [pn (str proj-name)]
                           (or (some #(when (= pn (:name %)) %) projs)
                               (err/raise :projection/unknown
                                          (str "no projection named `" pn "`")
                                          {:projection pn}))))
                st @(:state @session-box)
                cached-rep (:projection-report st)
                cached-rts (:projection-roundtrips st)
                computed (when (or (nil? cached-rep) (nil? cached-rts))
                           (when (seq projs)
                             (projection/ingest-project db (sdk-files/repo-file-list root) read-now {:roundtrip? true})))
                base-rep (or cached-rep
                             (when computed (dissoc computed :ops :docs))
                             {:files 0 :read 0 :findings [] :per-projection []})
                all-rts (or cached-rts
                            (when computed (mapv :roundtrip (:docs computed)))
                            [])
                shape-res (when (and (seq projs) (fs/exists? (rdf-process/python-path)))
                            (rdf-shapes/validate-shapes
                             host/host db (rdf-process/engine)
                             {:read-now read-now
                              :shape (when target (get-in target [:spec :shape]))
                              :grammar-db (grammar/grammar-db)}))
                violations (vec (or (:results shape-res) []))]
            (if target
              (let [pn (:name target)
                    linked (set (projection/linked-files db (sdk-files/repo-file-list root) target))
                    rts (filterv #(contains? linked (:path %)) all-rts)
                    per (filterv #(= pn (:projection %)) (:per-projection base-rep))
                    findings (filterv #(= pn (:projection %)) (:findings base-rep))]
                {:projection pn
                 :files (reduce + 0 (map :files per))
                 :read (reduce + 0 (map :read per))
                 :findings findings
                 :per-projection per
                 :violations violations
                 :conforms (if shape-res (:conforms shape-res) true)
                 :roundtrips rts
                 :roundtrip-summary {:total (count rts)
                                     :exact (count (filter :exact? rts))
                                     :with-losses (count (remove :exact? rts))
                                     :losses-by-kind (frequencies (mapcat :losses rts))}})
              (assoc base-rep
                     :violations violations
                     :conforms (if shape-res (:conforms shape-res) true)
                     :roundtrips all-rts
                     :roundtrip-summary {:total (count all-rts)
                                         :exact (count (filter :exact? all-rts))
                                         :with-losses (count (remove :exact? all-rts))
                                         :losses-by-kind (frequencies (mapcat :losses all-rts))}))))
        write-projection-fn
        (fn [rel-path fields opts]
          (ensure-writable! "write-projection!")
          (let [db (current-db)
                norm (authoring/normalize-rel-path rel-path)
                proj (if-let [pn (:projection opts)]
                       (let [pn-str (str pn)]
                         (or (some #(when (= pn-str (:name %)) %) (db/projections db))
                             (err/raise :projection/unknown
                                        (str "no projection named `" pn-str "`")
                                        {:projection pn-str})))
                       (or (projection/find-projection-for-path db (sdk-files/repo-file-list root) norm)
                           (err/raise :projection/unknown
                                      (str "no projection matches path `" norm "`")
                                      {:path norm})))
                _ (when (and (= false (get-in proj [:spec :edit-policy :allow-direct?]))
                             (not (:force? opts)))
                    (err/raise :projection/policy-denied
                               (str "direct write denied by `:edit-policy` on projection `" (:name proj) "` (pass {:force? true} to override)")
                               {:projection (:name proj) :path norm :edit-policy (get-in proj [:spec :edit-policy])}))
                _ (when-not (map? fields)
                    (err/raise :projection/bad-value
                               "write-projection! fields must be a map"
                               {:path norm :fields (pr-str fields)}))
                patch (into {} (map (fn [[k v]] [(str-key k) v])) (or fields {}))
                remove-keys (map str-key (or (:remove opts) []))
                base-src (cond
                           (string? (:base opts)) (:base opts)
                           :else (read-now norm))
                base-raw (if (string? base-src)
                           (->> (extract/extract-raw (get-in proj [:spec :template]) base-src)
                                (remove (fn [[_ v]] (or (nil? v) (= "" v))))
                                (into {}))
                           {})
                base-cleaned (reduce dissoc base-raw remove-keys)
                merged (reduce-kv (fn [m k v]
                                    (if (nil? v) (dissoc m k) (assoc m k v)))
                                  base-cleaned
                                  patch)
                new-text (projection/render db (:name proj) merged)
                save-res (guarded-save! @session-box reload-fn root norm
                                        {:content new-text
                                         :expected-hash (:expected-hash opts)
                                         :base (:base opts)}
                                        {:op :write-projection!
                                         :actor (:actor opts)
                                         :reason (:reason opts)
                                         :group (:group opts)})
                final-bytes (let [txt-now (or (read-now norm) new-text)]
                              (.getBytes txt-now "UTF-8"))]
            (assoc save-res
                   :written true
                   :projection (:name proj)
                   :content-hash (write-seen/content-hash final-bytes))))
        ;; The contribution log, kimun/contributions.edn: proposals and every
        ;; decision, in order (kimun.kernel.action.contributions).
        log-rel contributions-file
        read-events (fn [] (contributions/read-log (read-now log-rel) log-rel))
        log! (fn [events]
               (when (seq events)
                 (let [all (into (read-events) events)]
                   (guarded-save! @session-box nil root log-rel {:content (contributions/render all)}
                                  {:op :contribution-log :actor (:actor (first events))})))
               events)
        log-hook-proposals! (fn [results]
                              ;; what :propose hooks proposed, unless that hook's
                              ;; proposal is already pending (a react that fires
                              ;; again does not repeat it)
                              (let [open (into #{} (map (juxt :id :by)) (contributions/pending (read-events)))
                                    at (author/now-iso)]
                                (log! (vec (distinct
                                            (for [r results
                                                  :when (= :proposed (:status r))
                                                  p (:propositions r)
                                                  :when (not (contains? open [(:id p) (:by p)]))]
                                              (contributions/event :proposed (assoc p :author-kind :hook :at at))))))))
        run-hook (fn [hook-name subject]
                   (let [s @session-box
                         db (current-db)
                         k (if (string? hook-name) hook-name (str hook-name))
                         hook (get-in db [:hooks k])
                         _ (when-not hook
                             (err/raise :action/unknown-hook (str "no hook named `" k "` is declared") {:hook k}))
                         res (hooks/run! db hook {:type :manual :subject subject} (hook-opts s root))]
                     (when-let [ops (seq (hooks/session-ops [res]))]
                       (ensure-writable! "run-hook")
                       (session/transact! s ops))
                     (log-hook-proposals! [res])
                     res))
        react (fn []
                (let [s @session-box
                      db (current-db)
                      cert (support/certainty (second (support-input)))
                      results (hooks/on-support db cert (hook-opts s root))]
                  (when-let [ops (seq (hooks/session-ops results))]
                    (ensure-writable! "react")
                    (session/transact! s ops))
                  (log-hook-proposals! results)
                  {:certainty cert :hooks results}))
        author-of (fn [by] (author/resolve-author by (into {} (System/getenv)) (str root) "kimun-sdk"))
        context-file (fn [ctx]
                       ;; the kimun/*.clj file whose ns is ctx, else the path that ns names
                       (or (first (filter #(= ctx (file-context % (read-now %))) (sdk-files/kimun-files root)))
                           (str (str/replace (str/replace ctx "." "/") "-" "_") ".clj")))
        target-context (fn [to]
                         (let [{:keys [rel]} (authoring/safe-project-path root to {:must-exist? false})]
                           (when-not (and (str/ends-with? rel ".clj") (str/starts-with? rel "kimun/"))
                             (err/raise :declare/bad-target "declaration target must be a *.clj file under kimun/" {:to rel}))
                           (file-context rel (read-now rel))))
        ;; Declares (r a b) of `p` in `to` as add-declaration! does, keeping what
        ;; lived only in the session (hooks' propositions, closing facts) across
        ;; the reload, and requiring the relation's context when it is another.
        declare-keeping! (fn [to p note extra-ops]
                           (let [db (current-db)
                                 tctx (target-context to)
                                 rctx (get-in (db/relations db) [(:r p) :context])
                                 kept (vec (for [q (:propositions db) :when (nil? (:at q))]
                                             (-> q (dissoc :id :also-at) (assoc :op :assert))))
                                 res (add-declaration! root @session-box reload-fn to
                                                       (hooks/proposal-form (assoc p :context tctx))
                                                       (cond-> note
                                                         (and rctx (not= rctx tctx)) (assoc :require-context rctx)))]
                             (session/transact! @session-box (into kept extra-ops))
                             res))
        proposal-target (fn [p opts]
                          (or (:to opts)
                              (when (= :hook (:author-kind p))
                                (get-in (first (filter #(= (:by p) (hooks/origin %)) (db/hooks (current-db))))
                                        [:at :file]))
                              (when (:context p) (context-file (:context p)))
                              (err/raise :cli/usage (str "no file to declare proposal " (:id p) " in: give {:to \"kimun/….clj\"}")
                                         {:id (:id p)})))
        accept-proposal (fn [id opts]
                          (ensure-writable! "accept-proposal")
                          (let [p (contributions/proposal (read-events) id)
                                to (proposal-target p opts)
                                by (author-of (:by opts))
                                res (declare-keeping! to p {:by by :reason (str "accepted proposal " id)}
                                                      [(hooks/acceptance id by)])]
                            (log! [(contributions/event :accepted (assoc (select-keys p [:id :r :a :b :context])
                                                                        :by by :at (author/now-iso)))])
                            (assoc res :accepted id :by by)))
        dismiss-proposal (fn [id reason opts]
                           (ensure-writable! "dismiss-proposal")
                           (let [p (contributions/proposal (read-events) id)
                                 by (author-of (:by opts))
                                 fact (hooks/dismissal id reason by)]
                             (session/transact! @session-box [fact])
                             (log! [(contributions/event :dismissed (assoc (select-keys p [:id :r :a :b :context])
                                                                         :by by :reason reason :at (author/now-iso)))])
                             {:dismissed id :by by :reason reason}))
        replace-proposal (fn [id replacement reason opts]
                           (ensure-writable! "replace-proposal")
                           (when-not (and (string? reason) (not (str/blank? reason)))
                             (err/raise :action/no-reason "replacing a proposal needs a reason" {:id id}))
                           (let [p (contributions/proposal (read-events) id)
                                 to (proposal-target p opts)
                                 by (author-of (:by opts))
                                 q (assoc (contributions/check-proposition (current-db) replacement)
                                          :context (target-context to))
                                 new-id (db/proposition-id host/host q)
                                 res (declare-keeping! to q {:by by :reason reason} [])]
                             (log! [(contributions/event :replaced (assoc (select-keys p [:id :r :a :b :context])
                                                                        :by by :reason reason :replacement new-id
                                                                        :at (author/now-iso)))])
                             (assoc res :replaced id :replacement new-id :by by)))
        contribute! (fn [c opts]
                      (ensure-writable! "contribute!")
                      (let [db (current-db)
                            checked (contributions/check db c)
                            to (or (:to opts) default-contributions-target)
                            p (assoc checked :context (target-context to))
                            id (db/proposition-id host/host p)
                            {:keys [decision reason decided-by]} (hooks/decide db checked (hook-opts @session-box root))
                            ev (assoc p :id id :author-kind :model :at (author/now-iso)
                                      :decided-by decided-by :reason reason)]
                        (case decision
                          :accept (do (declare-keeping! to p {:by (:by p) :reason (:why p) :probability (:probability p)} [])
                                      (log! [(contributions/event :auto-accepted ev)]))
                          :propose (log! [(contributions/event :proposed ev)])
                          :discard (log! [(contributions/event :auto-discarded ev)]))
                        {:id id :decision decision :reason reason :decided-by decided-by}))
        correct! (fn [prop-id reason opts]
                   (ensure-writable! "correct!")
                   (when-not (and (string? reason) (not (str/blank? reason)))
                     (err/raise :action/no-reason "correcting a calculated proposition needs a reason" {:id prop-id}))
                   (let [raw (str prop-id)
                         id (if (str/starts-with? raw "prop:") (subs raw 5) raw)
                         db (current-db)
                         p (first (filter #(= id (:id %)) (:propositions db)))]
                     (when-not p
                       (err/raise :action/unknown-proposal (str "no proposition " (pr-str id)) {:id id}))
                     (when (not= :calculated (:how p))
                       (err/raise :action/not-calculated
                                  (str "only :calculated propositions can be corrected, got " (pr-str (:how p)))
                                  {:id id :how (:how p)}))
                     (let [to (or (:to opts) default-corrections-target)
                           tctx (target-context to)
                           {:keys [abs rel]} (authoring/safe-project-path root to {:must-exist? false})
                           by (author-of (:by opts))
                           kept (vec (for [q (:propositions db) :when (nil? (:at q))]
                                       (-> q (dissoc :id :also-at) (assoc :op :assert))))
                           has-rel? (some #(and (= (str (or tctx (default-decl-context rel))) (:context %))
                                                (= "correction" (:name %)))
                                          (vals (:relations db)))
                           _ (when (or (not (fs/regular-file? abs)) (not has-rel?))
                               (add-declaration! root @session-box reload-fn rel
                                                 "(relation correction \"Marks a calculated proposition as rejected by a person.\" {:kind :annotation})"
                                                 {:context (or tctx (default-decl-context rel)) :by by}))
                           res (add-declaration! root @session-box reload-fn rel
                                                 (str "(correction prop:" id " " (pr-str reason) ")")
                                                 {:by by :reason reason})]
                       (when (seq kept)
                         (session/transact! @session-box kept))
                       (assoc res :corrected id :by by :reason reason))))
        ;; assert! (K5): a session assertion persisted as a declaration. Unlike
        ;; assert-prop (session only, dropped by reload!), assert! writes the
        ;; (r a b) form into the declaration file of the proposition's context
        ;; through add-declaration! (the K1 activity funnel), so it survives
        ;; reload!, is versioned by git and can be reverted with revert!.
        ;; retract! removes that form again (ops.declare/remove-form!).
        assert-impl! (fn [prop-map opts]
                       (ensure-writable! "assert!")
                       (let [db (current-db)
                             checked (contributions/check-proposition db prop-map)
                             by (author-of (or (:by opts) (:actor opts)))
                             to (or (:to opts)
                                    (let [ctx (or (:context opts) (get-in db [:relations (:r checked) :context]))]
                                      (when-not (and ctx (seq (str ctx)) (not (str/starts-with? (str ctx) "vocab.")))
                                        (err/raise :persist/no-context
                                                   (str "assert! cannot tell where to declare " (pr-str (:r checked))
                                                        ": its relation has no context; give {:context ctx} or {:to \"kimun/….clj\"}")
                                                   {:r (:r checked)}))
                                      (or (first (filter #(= (str ctx) (file-context % (read-now %))) (sdk-files/kimun-files root)))
                                          (str "kimun/" (-> (str ctx) (str/replace "." "/") (str/replace "-" "_")) ".clj"))))
                             tctx (target-context to)
                             rctx (get-in db [:relations (:r checked) :context])
                             p (assoc checked :context tctx)
                             id (db/proposition-id host/host p)
                             res (add-declaration! root @session-box reload-fn to
                                                   (hooks/proposal-form p)
                                                   (cond-> {:by by :reason (:reason opts) :group (:group opts)
                                                            :op :assert!
                                                            :ns-docstring (str "Propositions asserted from a session with assert! in context " tctx ".")}
                                                     (and rctx (not= rctx tctx)) (assoc :require-context rctx)
                                                     (:context opts) (assoc :context (str (:context opts)))
                                                     (:expected-hash opts) (assoc :expected-hash (:expected-hash opts))))]
                         (assoc res :persisted true :id id
                                :proposition (first (filter #(= id (:id %)) (:propositions (current-db)))))))
        retract-impl! (fn [prop-id opts]
                        (ensure-writable! "retract!")
                        (let [raw (str prop-id)
                              id (if (str/starts-with? raw "prop:") (subs raw 5) raw)
                              db (current-db)
                              p (first (filter #(= id (:id %)) (:propositions db)))]
                          (when-not p
                            (err/raise :action/unknown-proposal (str "no proposition " (pr-str id)) {:id id}))
                          (let [file (get-in p [:at :file])]
                            (when-not file
                              (err/raise :persist/not-persisted
                                         (str "proposition " id " is not declared in any kimun/*.clj file: it lives only in this session (assert! persists a proposition; assert-prop is session-only)")
                                         {:id id}))
                            (let [tctx (target-context file)
                                  form (hooks/proposal-form (assoc p :context tctx))
                                  by (author-of (or (:by opts) (:actor opts)))
                                  res (ops-decl/remove-form! [form]
                                                             {:to file :by by :actor by :reason (:reason opts)
                                                              :group (:group opts) :op :retract!}
                                                             {:cwd (str root) :env (into {} (System/getenv))})
                                  data (:data res)]
                              (when-not (:removed data)
                                (err/raise :persist/not-persisted
                                           (str "the form declaring " id " was not found in " file)
                                           {:id id :file file :form form}))
                              (invoke-reload! reload-fn [file])
                              (-> data (dissoc :root) (assoc :retracted id :removed true :proposition p))))))
        ask-contributor! (fn [nm request]
                           (ensure-writable! "ask-contributor!")
                           (let [c (contrib/lookup contributors nm)
                                 answers (contributor/contribute c (contributor/check-request request))]
                             (when-not (sequential? answers)
                               (err/raise :action/bad-contributor
                                          (str "contributor `" nm "` must answer a sequence of contributions, got " (pr-str answers))
                                          {:name (str nm)}))
                             (mapv #(contribute! % {}) answers)))
        vocab-overlay (atom nil)
        ref-ctx {:file? (fn [rel]
                          (fs/regular-file? (:abs (authoring/safe-project-path root rel {:must-exist? false}))))
                 :members (fn [pattern] (props/members (str pattern) (sdk-files/repo-file-list root)))
                 :generated-paths (fn [] (map :path (:recipes (read-all-propositions root cache-opts))))
                 :load-vocab-db (fn [prefixes]
                                  (let [vs (or @vocab-overlay
                                               (let [s (session/open {:root root})]
                                                 (reset! vocab-overlay s)
                                                 s))]
                                    (doseq [p prefixes]
                                      (session/ensure-vocab! vs p))
                                    (:db (session/snapshot vs))))
                 :anchor-state (fn [path locator]
                                 (:status (first (declared-anchors/states
                                                  host/host
                                                  [{:id "resolve-ref" :r "resolve-ref" :at {:file "resolve-ref" :line 0}
                                                    :a {:anchor {:path path :locator locator}} :b {:term "resolve-ref"}}]
                                                  {:read-now read-now :languages languages/default}))))}]
    (merge
     (let [ctx {:root root :current-db current-db :read-now read-now
                :ensure-writable! ensure-writable! :session-box session-box
                :repo-files #(sdk-files/repo-file-list root)}]
       (merge (sdk-graph/fns ctx) (sdk-rdf/fns ctx) (sdk-corpus/fns ctx) (sdk-scxml/fns ctx) (sdk-types/fns ctx)))
    {'sdk-catalog
     (fn []
       {:repl repl/help-entries
        :sdk sdk-catalog/entries})

     'list-files
     (fn
       ([] (sdk-files/repo-file-list root))
       ([pattern]
        (props/members (str pattern) (sdk-files/repo-file-list root))))

     'grep
     (fn
       ([pattern] (sdk-grep/grep-project root pattern {}))
       ([pattern opts] (sdk-grep/grep-project root pattern (or opts {}))))

     'read-file
     (fn [rel-path]
       (let [{:keys [abs rel kind]} (authoring/safe-project-path root rel-path {:must-exist? true})
             content (slurp (str abs))
             lines (str/split-lines content)]
         {:path rel
          :kind kind
          :content content
          :line-count (if (empty? content) 0 (count lines))}))

     'anchors anchors-fn

     'projection-rules
     (fn [proj-name]
       (projection/projection-rules (current-db) (str proj-name)))

     'projection-report
     (fn
       ([] (projection-report-fn nil))
       ([proj-name] (projection-report-fn proj-name)))

     'write-projection!
     (fn
       ([rel-path fields] (write-projection-fn rel-path fields {}))
       ([rel-path fields opts] (write-projection-fn rel-path fields (or opts {}))))

     'fields-remove!
     (fn
       ([rel-path remove-keys]
        (let [ks (if (coll? remove-keys) remove-keys [remove-keys])]
          (write-projection-fn rel-path {} {:remove ks})))
       ([rel-path remove-keys opts]
        (let [ks (if (coll? remove-keys) remove-keys [remove-keys])]
          (write-projection-fn rel-path {} (assoc (or opts {}) :remove ks)))))

     'pkg-new!
     (fn [opts]
       (ensure-writable! "pkg-new!")
       (ops-pkg/create-package! root (or opts {})))

     'preview
     (fn
       ([] (let [{:keys [recipes propositions paths]} (read-all-propositions root)
                 ask-ctx {:propositions propositions :paths paths :read-now read-now}]
             (generate/preview host/host recipes ask-ctx {})))
       ([paths-arg]
        (let [{:keys [recipes propositions paths]} (read-all-propositions root)
              req (if (string? paths-arg) [paths-arg] (vec paths-arg))
              ask-ctx {:propositions propositions :paths paths :read-now read-now}]
          (generate/preview host/host recipes ask-ctx {:paths req}))))

     'view-data
     (fn [x]
       (with-certainty (views/view-data (current-db) x {:exists? file-exists?})
         (support/certainty (second (support-input)))))

     'certainty
     (fn
       ([] (support/certainty (second (support-input))))
       ([node] (support/certainty (second (support-input)) node)))

     'consequences
     (fn
       ([] (apply support/consequences (support-input)))
       ([node] (let [[ps rows] (support-input)] (support/consequences ps rows node))))

     'reanchor!
     (fn [opts]
       (ensure-writable! "reanchor!")
       (let [{:keys [to form replaces]} (support/reanchor-form (first (support-input)) opts)
             by (author/resolve-author (:by opts) (into {} (System/getenv)) (str root) "kimun-sdk")]
         (assoc (add-declaration! root @session-box reload-fn to form {:by by :reason (:reason opts) :replaces replaces})
                :replaces replaces)))

     'correct!
     (fn
       ([prop-id reason] (correct! prop-id reason {}))
       ([prop-id reason opts] (correct! prop-id reason (or opts {}))))

     'pkg-check
     (fn
       ([] (pkg-resolver/check-project root {}))
       ([opts] (pkg-resolver/check-project root (or opts {}))))

     'decompose-doc decompose-fn

     'recompose-doc
     (fn [kind blocks]
       (authoring/recompose-document kind blocks))

     'write-file!
     (fn
       ([rel-path content] (write-file! rel-path content nil))
       ([rel-path content opts] (write-file! rel-path content opts)))

     'save-blocks!
     (fn
       ([rel-path blocks] (save-blocks! rel-path blocks nil))
       ([rel-path blocks opts] (save-blocks! rel-path blocks opts)))

     'edit-file!
     (fn
       ([rel-path edits] (edit-file! rel-path edits nil))
       ([rel-path edits opts] (edit-file! rel-path edits opts)))

     'author-structural-edit!
     (fn [rel-path op opts]
       (let [doc (decompose-fn rel-path)
             blocks (:blocks doc)
             edited (case op
                      :move (authoring/move-block blocks (:from-idx opts) (:to-idx opts))
                      :wrap (authoring/wrap-block blocks (:idx opts) opts)
                      :unwrap (authoring/unwrap-block blocks (:idx opts) opts)
                      :extract (authoring/extract-block blocks (:idx opts) opts)
                      (err/raise :author/invalid-op (str "unknown structural op: " (pr-str op)) {:op op}))]
         (save! "author-structural-edit!" rel-path {:blocks edited}
                {:expected-hash (or (:expected-hash opts) (:content-hash doc))
                 :base (:base opts)})))

     'propagation-plan
     (fn
       ([edited-path] (let [[ps rows] (support-input)]
                        (propagate/propagation-plan ps nil rows edited-path)))
       ([edited-path before-rows] (let [[ps rows] (support-input)]
                                    (propagate/propagation-plan ps before-rows rows edited-path))))

     'reversibility
     (fn [preview-entry]
       (generate/reversibility preview-entry))

     'writeback-plan
     (fn [preview-entry edited-blocks]
       (generate/writeback-plan read-now preview-entry edited-blocks))

     'diagram-amend-form
     (fn [prop action args]
       (case action
         :redirect (amend/redirect-form prop args (:reason args))
         :retype (amend/retype-form prop (:relation args) (:reason args) args)
         :rename (amend/rename-form prop args (:reason args))
         (err/raise :amend/unknown-action (str "unknown amend action: " (pr-str action)) {:action action})))

     'declare-add!
     (fn
       ([to-file form]
        (ensure-writable! "declare-add!")
        (add-declaration! root @session-box reload-fn to-file form {}))
       ([to-file form opts]
        (ensure-writable! "declare-add!")
        (add-declaration! root @session-box reload-fn to-file form (or opts {}))))

     'assert!
     (fn
       ([prop] (assert-impl! prop {}))
       ([prop opts] (assert-impl! prop (or opts {})))
       ([r a b] (assert-impl! {:r r :a a :b b} {}))
       ([r a b opts] (assert-impl! {:r r :a a :b b} (or opts {}))))

     'retract!
     (fn
       ([prop-id] (retract-impl! prop-id {}))
       ([prop-id opts] (retract-impl! prop-id (or opts {}))))

     'generate!
     (fn
       ([] (run-generate! false))
       ([{:keys [check]}] (run-generate! check)))

     'save-many!
     (fn
       ([entries]
        (ensure-writable! "save-many!")
        (guarded-save-many! @session-box reload-fn root entries {}))
       ([entries opts]
        (ensure-writable! "save-many!")
        (guarded-save-many! @session-box reload-fn root entries (or opts {}))))

     'ref
     (fn [x]
       (if (string? x) (ref/parse x) (ref/render x)))

     'resolve-ref
     (fn [x]
       (resolve-reference (current-db) ref-ctx x))

     'hooks
     (fn []
       (mapv (fn [{:keys [name doc spec by context at]}]
               (merge {:name name :doc doc :by by :context context :at at}
                      (select-keys spec [:on :when :effect :scope :class :projection])))
             (db/hooks (current-db))))

     'policy-for
     (fn [target]
       (let [arg (cond
                   (map? target) target
                   (symbol? target) {:a target}
                   :else {:a (str target)})
             resolved (hooks/policy-for (current-db) arg)]
         (cond-> (dissoc resolved :hook)
           (:hook resolved) (assoc :hook (:name (:hook resolved))))))

     'declaration-errors
     (fn []
       (vec (or (:declaration-errors @(:state @session-box)) [])))

     'run-hook
     (fn
       ([hook-name] (run-hook hook-name nil))
       ([hook-name subject] (run-hook hook-name subject)))

     'react react

     'proposals
     (fn [] (contributions/pending (read-events)))

     'accept-proposal
     (fn
       ([id] (accept-proposal id nil))
       ([id opts] (accept-proposal id (or opts {}))))

     'dismiss-proposal
     (fn
       ([id reason] (dismiss-proposal id reason nil))
       ([id reason opts] (dismiss-proposal id reason (or opts {}))))

     'replace-proposal
     (fn
       ([id replacement reason] (replace-proposal id replacement reason {}))
       ([id replacement reason opts] (replace-proposal id replacement reason (or opts {}))))

     'contribute!
     (fn
       ([c] (contribute! c {}))
       ([c opts] (contribute! c (or opts {}))))

     'contribution-log
     (fn
       ([] (read-events))
       ([{:keys [by]}] (if (some? by) (contributions/for-author (read-events) by) (read-events))))

     'ask-contributor! ask-contributor!

     'reload!
     (fn []
       (ensure-writable! "reload!")
       (if reload-fn
         (reload-fn)
         (do (activity/rebuild-mirror! root @session-box)
             (db/summary (current-db)))))

     'activities
     (fn
       ([] (activity/filter-activities root {}))
       ([opts] (activity/filter-activities root (or opts {}))))

     'activity
     (fn [id] (activity/activity root id))

     'delete-file!
     (fn
       ([path] (ensure-writable! "delete-file!")
        (if (activity/outside-project? root path {:external-roots external-roots})
          (activity/delete-file! root path {:actor "kimun" :session @session-box :external-roots external-roots :after-activity-fn (after-activity-fn @session-box root)})
          (guarded-save-many! @session-box reload-fn root [{:path path :delete? true}] {:op :delete-file!})))
       ([path opts] (ensure-writable! "delete-file!")
        (if (activity/outside-project? root path {:external-roots (or (:external-roots opts) external-roots)})
          (activity/delete-file! root path (funnel-opts @session-box root {:op :delete-file! :actor (:actor opts) :reason (:reason opts) :group (:group opts) :external-roots (:external-roots opts)}))
          (guarded-save-many! @session-box reload-fn root [{:path path :delete? true}] (assoc (or opts {}) :op :delete-file!)))))

     'revert!
     (fn
       ([target] (ensure-writable! "revert!")
        (let [res (activity/revert! root target {:actor "kimun" :session @session-box :external-roots external-roots :after-activity-fn (after-activity-fn @session-box root)})
              paths (mapv :path (get-in res [:activity :entries]))]
          (when (seq paths) (invoke-reload! reload-fn paths))
          (activity/rebuild-mirror! root @session-box)
          res))
       ([target opts] (ensure-writable! "revert!")
        (let [res (activity/revert! root target (funnel-opts @session-box root {:op :revert :actor (:actor opts) :reason (:reason opts) :group (:group opts) :external-roots (:external-roots opts)}))
              paths (mapv :path (get-in res [:activity :entries]))]
          (when (seq paths) (invoke-reload! reload-fn paths))
          (activity/rebuild-mirror! root @session-box)
          res)))})))
