(ns kimun.ops.detector
  "Resident incremental mutation detector and closed rule planner/dispatcher
   (`kimun.ops.detector`, Point 10).

   Keeps one warm `kimun.lib.session.session` open alongside a git-blob
   watermark (`kimun.lib.session.engine/compute-watermark`), previous declaration
   sources, Sostén baseline, and idempotency seals so repeated `tick!` calls:
   - short-circuit to `:noop` with zero file/declaration/projection work when
     neither declarations nor tracked/untracked project files changed;
   - retract and re-ingest only changed/deleted files on `:incremental-files`,
     emitting `:file-changed` (plus SCXML `on-retract` inspection for deleted
     subjects) and `:doc-edited`;
   - perform a tolerant reload on `:rebuild`, emitting `:contract-changed` and
     `:declaration-broken`;
   - check affected Sostén anchors emitting `:anchor-changed` for `:moved` /
     `:loose` subjects;
   - match closed `(mutation × class) -> action` rules
     (`kimun.kernel.action.rules`) guarded by canonical SHA-256 idempotency
     seals."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [kimun.action.interface.hooks :as hooks]
            [kimun.action.interface.rules :as rules]
            [kimun.anchoring.interface.declared :as declared-anchors]
            [kimun.base.interface.canon :as canon]
            [kimun.base.interface.err :as err]
            [kimun.graph.interface.db :as db]
            [kimun.ports.interface.default :as host]
            [kimun.ports.interface.git :as git]
            [kimun.ports.interface.seen :as seen]
            [kimun.support.interface.support :as support]
            [kimun.languages.interface.languages :as languages]
            [kimun.scxml.interface :as scxml]
            [kimun.session.interface.engine :as engine]
            [kimun.session.interface.session :as session]
            [kimun.ops.author :as author]
            [kimun.ops.plugins :as plugins]))

(defn- clean-rel
  "Normalizes a relative path with forward slashes and no leading `./`."
  [p]
  (-> (str p)
      (str/replace "\\" "/")
      (str/replace #"^(\./)+" "")))

(defn- seal-file-path
  "Path to optional persisted idempotency seals (`<root>/.kimun/detector-seals.edn`
   unless overridden by `:seal-path`)."
  [root {:keys [seal-path]}]
  (or seal-path
      (str (fs/path root ".kimun" "detector-seals.edn"))))

(defn- load-seals
  "Loads persisted SHA-256 idempotency seals if the seal file already exists."
  [path]
  (if (fs/regular-file? path)
    (try
      (let [v (edn/read-string (slurp path))]
        (if (set? v) v (set (or v []))))
      (catch Exception _ #{}))
    #{}))

(defn- persist-seals!
  "Persists `seals` to `path` only when explicit `:persist-seals?`/`:seal-path`
   is requested or `<root>/.kimun/` already exists."
  [root opts path seals]
  (when (or (:persist-seals? opts)
            (:seal-path opts)
            (fs/directory? (fs/path root ".kimun")))
    (fs/create-dirs (fs/parent path))
    (spit path (pr-str (into (sorted-set) seals)))))

(defn- seen-baseline
  "Git baseline commit used for Sostén anchor comparison (`seen.edn` pointer or
   `HEAD`, nil outside git or before the first commit)."
  [root]
  (let [sdir (str (fs/path root ".kimun"))]
    (or (seen/read-pointer sdir root)
        (try
          (git/repo-head root)
          (catch clojure.lang.ExceptionInfo e
            (if (#{:git/not-a-repository :git/no-commits} (:type (ex-data e)))
              nil
              (throw e)))))))

(defn- doc-subject-classes
  "Returns sorted vector of classes known in `db` for document/file path `p`."
  [db p]
  (let [rel (clean-rel p)
        term-classes (hooks/subject-classes db {:a {:term (str "doc:" rel)}})
        raw-classes (hooks/subject-classes db {:a {:term rel}})]
    (vec (sort (into term-classes raw-classes)))))

(defn- prop-source-path
  "Normalized source path associated with proposition `p`, if any."
  [p]
  (some-> (or (:source p) (get-in p [:at :file])) clean-rel))

(defn- retract-plans-for-deleted
  "Computes SCXML `on-retract` candidate transitions for subjects tied to
   deleted file paths `deleted-paths` against pre-retraction `db`."
  [db deleted-paths]
  (let [del-set (into #{} (map clean-rel) deleted-paths)
        mids (scxml/machine-ids db)]
    (if (or (empty? del-set) (empty? mids))
      {}
      (let [by-path (reduce (fn [m p]
                              (let [sp (prop-source-path p)
                                    ap (some-> (or (get-in p [:a :anchor :path])
                                                   (get-in p [:b :anchor :path]))
                                               clean-rel)
                                    a-term (or (get-in p [:a :term])
                                               (get-in p [:a :doc]))
                                    matched (filterv del-set (remove nil? [sp ap]))]
                                (if (and (seq matched) (string? a-term) (not (str/blank? a-term)))
                                  (reduce (fn [acc path]
                                            (update acc path (fnil conj #{}) a-term))
                                          m
                                          matched)
                                  m)))
                            {}
                            (:propositions db))]
        (into {}
              (for [p del-set]
                (let [subjects (into #{(str "doc:" p) p} (get by-path p))
                      transitions (vec
                                   (for [subj (sort subjects)
                                         mid mids
                                         :let [res (try
                                                     (scxml/on-retract db mid subj)
                                                     (catch Exception _ nil))]
                                         :when (and res (:allowed? res))]
                                     {:machine mid
                                      :subject subj
                                      :transition res}))]
                  [p transitions])))))))

(defn- anchor-rows-and-certainty
  "Resolves declared anchor states in `db` for `target-paths` (nil = all anchor
   propositions), compared against git `sha` when present, returning
   `{:rows :certainty :consequences}`."
  [root db sha target-paths]
  (let [read-now (plugins/project-reader root)
        all-ps (:propositions db)
        anchor-ps (filterv (fn [p]
                             (let [pa (some-> (get-in p [:a :anchor :path]) clean-rel)
                                   pb (some-> (get-in p [:b :anchor :path]) clean-rel)]
                               (and (or pa pb)
                                    (or (nil? target-paths)
                                        (contains? target-paths pa)
                                        (contains? target-paths pb)))))
                           all-ps)]
    (if (empty? anchor-ps)
      {:rows [] :certainty {} :consequences []}
      (let [now-rows (declared-anchors/states host/host anchor-ps
                                              {:read-now read-now :languages languages/default})
            cmp-rows (when sha
                       (let [chg (-> (into #{} (mapcat (juxt :path :from))
                                           (remove nil? (git/changed-since root sha [".kimun"])))
                                     (disj nil))]
                         (declared-anchors/states host/host anchor-ps
                                                  {:read-now read-now
                                                   :languages languages/default
                                                   :read-then #(git/show root sha %)
                                                   :changed chg})))
            rows (support/compared-rows anchor-ps now-rows cmp-rows)
            cert (support/certainty rows)
            cons (support/consequences all-ps rows)]
        {:rows rows :certainty cert :consequences cons}))))

(defn- anchor-events
  "Emits `:anchor-changed` events for every node in `cert` whose Sostén state
   is `:moved` or `:loose`."
  [db {:keys [rows certainty]}]
  (let [rows-by-node (group-by :other-ref rows)]
    (->> certainty
         (keep (fn [[node-ref st]]
                 (when (#{:moved :loose} st)
                   (let [r-rows (get rows-by-node node-ref)
                         hashes (mapv #(select-keys % [:proposition :status :hash :before :lines]) r-rows)
                         shash (canon/digest host/host {:ref node-ref :state st :rows hashes})
                         path (some-> (first r-rows) :anchor :path)
                         classes (hooks/subject-classes db {:a {:term node-ref}})]
                     (cond-> {:mutation :anchor-changed
                              :certainty st
                              :subject node-ref
                              :state-hash shash
                              :classes classes}
                       path (assoc :path path))))))
         (sort-by (juxt :subject :state-hash))
         vec)))

(defn- apply-action
  "Executes a single planned closed rule action over `session` / `root`."
  [session root {:keys [action event machine transition] :as plan}]
  (let [db (:db (session/snapshot session))]
    (case action
      :reindex
      {:seal (:seal plan)
       :rule (:rule plan)
       :action action
       :status :executed
       :summary (db/summary db)}

      :revalidate
      (let [sha (seen-baseline root)
            {:keys [certainty consequences]} (anchor-rows-and-certainty root db sha nil)]
        {:seal (:seal plan)
         :rule (:rule plan)
         :action action
         :status :executed
         :certainty certainty
         :consequences consequences})

      (:propose :accept :needs-human)
      (let [subj (or (:subject event) (:path event))
            scxml-res (when (and machine transition subj)
                        (try
                          (scxml/transition db machine subj transition)
                          (catch Exception _ nil)))]
        (cond-> {:seal (:seal plan)
                 :rule (:rule plan)
                 :action action
                 :subject subj
                 :status (if scxml-res :transition-planned :recorded)}
          scxml-res (assoc :scxml scxml-res)))

      :regenerate
      {:seal (:seal plan)
       :rule (:rule plan)
       :action action
       :subject (:subject event)
       :status :planned})))

(defn open-detector
  "Opens a resident mutation detector anchored at project directory `cwd` (or
   root). Keeps one live `session`, current git watermark, declaration
   sources, and idempotency seals (`<root>/.kimun/detector-seals.edn`).

   Options:
   - `:rules` declarative closed rules validated via `rules/check-rule`
   - `:tolerant?` isolate broken declarations (default `true`)
   - `:memory?` / `:memory` force in-memory engine (default inherits project auto)
   - `:execute?` whether matched rule actions execute on `tick!` (default `true`)
   - `:seal-path` / `:persist-seals?` control on-disk idempotency seal persistence"
  ([cwd] (open-detector cwd {}))
  ([cwd opts]
   (let [root (plugins/project-root (or cwd "."))
         rules (mapv rules/check-rule (or (:rules opts) []))
         tol? (if (contains? opts :tolerant?) (boolean (:tolerant? opts)) true)
         sess-opts (cond-> {:tolerant? tol?}
                     (or (:memory? opts) (:memory opts)) (assoc :memory true)
                     (:engine opts) (assoc :engine (:engine opts)))
         info (plugins/open-project-session (str root) sess-opts)
         sources (plugins/project-sources root)
         all-files (plugins/repo-files root)
         wm (engine/compute-watermark host/host root sources all-files)
         spath (seal-file-path root opts)
         seals (load-seals spath)
         snap (session/snapshot (:session info))
         db (:db snap)
         sha (seen-baseline root)
         sosten (anchor-rows-and-certainty root db sha nil)]
     {:root (str root)
      :opts (assoc opts :rules rules :tolerant? tol?)
      :state (atom {:session (:session info)
                    :sources sources
                    :watermark wm
                    :seals seals
                    :seal-path spath
                    :baseline-sha sha
                    :certainty (:certainty sosten)
                    :consequences (:consequences sosten)
                    :declaration-errors (:declaration-errors snap)
                    :reading-errors (:reading-errors info)
                    :ticks 0
                    :last-tick nil
                    :closed? false})})))

(defn close-detector!
  "Closes the resident session and engine handles owned by `detector`."
  [detector]
  (when detector
    (let [{:keys [session]} @(:state detector)]
      (when session
        (try (session/close! session) (catch Exception _ nil)))
      (swap! (:state detector) assoc :closed? true :session nil)))
  nil)

(defn detector-status
  "Returns a JSON/EDN-safe status snapshot for resident `detector`."
  [detector]
  (let [{:keys [session watermark seals ticks last-tick closed?
                certainty consequences declaration-errors reading-errors]} @(:state detector)
        db (when session (:db (session/snapshot session)))]
    {:root (:root detector)
     :closed? (boolean closed?)
     :ticks ticks
     :seals-count (count seals)
     :watermark (select-keys watermark [:head :decl-fp :schema-version :parser-version])
     :tracked-files (count (:files watermark))
     :summary (when db (db/summary db))
     :certainty certainty
     :consequences consequences
     :declaration-errors declaration-errors
     :reading-errors reading-errors
     :last-tick last-tick}))

(defn- diff-decl-sources
  "Finds changed, added, or removed declaration `.clj` files between `old-sources`
   and `new-sources`."
  [old-sources new-sources]
  (let [old-m (into {} (map (juxt (comp clean-rel :file) :text)) old-sources)
        new-m (into {} (map (juxt (comp clean-rel :file) :text)) new-sources)
        all-keys (into (sorted-set) (concat (keys old-m) (keys new-m)))]
    (vec (for [k all-keys
               :let [ot (get old-m k)
                     nt (get new-m k)]
               :when (not= ot nt)]
           {:path k
            :change (cond (nil? ot) :added
                          (nil? nt) :deleted
                          :else :modified)
            :state-hash (canon/digest host/host (or nt (str "deleted:" k ":" (canon/digest host/host (or ot "")))))}))))

(defn tick!
  "Advances resident `detector` by one sensing cycle against the workspace.
   Returns `{:ok true :mode :noop|:incremental-files|:rebuild :ticks n
   :events [...] :actions [...] :skipped-seals [...] :certainty ...
   :consequences ... :declaration-errors [...] :observed-at ...}`."
  ([detector] (tick! detector {}))
  ([detector opts]
   (let [root (:root detector)
         st-atom (:state detector)
         st @st-atom]
     (when (:closed? st)
       (err/raise :detector/closed "resident detector has been closed" {:root root}))
     (let [det-opts (:opts detector)
           tol? (if (contains? opts :tolerant?) (boolean (:tolerant? opts)) (:tolerant? det-opts))
           full? (boolean (:full? opts))
           execute? (if (contains? opts :execute?)
                      (boolean (:execute? opts))
                      (if (contains? det-opts :execute?) (boolean (:execute? det-opts)) true))
           dry-run? (boolean (:dry-run? opts))
           rules (mapv rules/check-rule (or (:rules opts) (:rules det-opts) []))
           session (:session st)
           old-wm (:watermark st)
           old-sources (:sources st)
           sources (plugins/project-sources root)
           all-files (plugins/repo-files root)
           new-wm (engine/compute-watermark host/host root sources all-files)
           raw-diff (engine/diff-watermarks old-wm new-wm)
           mode (if full? :rebuild (:mode raw-diff))
           sha (or (seen-baseline root) (:baseline-sha st))]
       (if (and (= :noop mode) (not full?))
         (let [now (author/now-iso)
               res {:ok true
                    :mode :noop
                    :ticks (inc (:ticks st))
                    :observed-at now
                    :events []
                    :actions []
                    :skipped-seals []
                    :certainty (:certainty st)
                    :consequences (:consequences st)
                    :declaration-errors (:declaration-errors st)
                    :reading-errors (:reading-errors st)}]
           (swap! st-atom #(-> %
                               (update :ticks inc)
                               (assoc :last-tick (select-keys res [:mode :observed-at :ticks]))))
           res)

         (let [db-before (:db (session/snapshot session))
               old-files (or (:files old-wm) {})
               new-files (or (:files new-wm) {})
               step
               (case mode
                 :incremental-files
                 (let [deleted (vec (sort (:deleted-files raw-diff)))
                       changed (vec (sort (:changed-files raw-diff)))
                       retract-set (into (set deleted) changed)
                       retract-plans (retract-plans-for-deleted db-before deleted)
                       {:keys [db-after reading-errors]}
                       (plugins/apply-incremental-files!
                        root session retract-set changed
                        {:sources sources
                         :tol? tol?
                         :watermark new-wm
                         :activity-fn (fn [touched delta-db]
                                        (engine/prov-activity host/host
                                                              {:actor (or (:actor opts) "detector")
                                                               :retract-sources touched
                                                               :asserted-ids (mapv :id (:propositions delta-db))
                                                               :used-hashes (select-keys new-files (vec touched))}))})
                       del-events (mapv (fn [p]
                                          (let [rplans (get retract-plans p)
                                                shash (str "deleted:" p ":" (or (:head new-wm) "wt") ":" (get old-files p))]
                                            (cond-> {:mutation :file-changed
                                                     :change :deleted
                                                     :path p
                                                     :subject (str "doc:" p)
                                                     :state-hash shash
                                                     :classes (doc-subject-classes db-before p)}
                                              (seq rplans) (assoc :on-retract rplans))))
                                        deleted)
                       chg-events (mapv (fn [p]
                                          (let [added? (not (contains? old-files p))
                                                shash (get new-files p)]
                                            {:mutation (if added? :file-changed :doc-edited)
                                             :change (if added? :added :modified)
                                             :path p
                                             :subject (str "doc:" p)
                                             :state-hash shash
                                             :classes (doc-subject-classes db-after p)}))
                                        changed)
                       sosten (anchor-rows-and-certainty root db-after sha retract-set)
                       a-events (anchor-events db-after sosten)
                       all-sosten (anchor-rows-and-certainty root db-after sha nil)]
                   {:db-after db-after
                    :events (vec (concat del-events chg-events a-events))
                    :certainty (:certainty all-sosten)
                    :consequences (:consequences all-sosten)
                    :declaration-errors (:declaration-errors st)
                    :reading-errors reading-errors})

                 ;; :rebuild or :full?
                 (let [rdata (plugins/reading-assert-ops root sources all-files tol?)
                       post-db-fn (plugins/projection-post-db-fn root sources)
                       _ (session/reload! session {:sources sources
                                                   :post-source-ops (:ops rdata)
                                                   :post-db-fn post-db-fn
                                                   :tolerant? tol?})
                       snap (session/snapshot session)
                       db-after (:db snap)
                       decl-errs (vec (or (:declaration-errors snap) []))
                       decl-diffs (diff-decl-sources old-sources sources)
                       contract-events (mapv (fn [{:keys [path change state-hash]}]
                                               {:mutation :contract-changed
                                                :change change
                                                :path path
                                                :subject path
                                                :state-hash state-hash
                                                :classes []})
                                             decl-diffs)
                       broken-events (mapv (fn [e]
                                             {:mutation :declaration-broken
                                              :path (:file e)
                                              :subject (:file e)
                                              :error e
                                              :state-hash (canon/digest host/host e)
                                              :classes []})
                                           decl-errs)
                       file-events (vec
                                    (concat
                                     (for [p (sort (:deleted-files raw-diff))]
                                       {:mutation :file-changed
                                        :change :deleted
                                        :path p
                                        :subject (str "doc:" p)
                                        :state-hash (str "deleted:" p ":" (get old-files p))
                                        :classes (doc-subject-classes db-before p)})
                                     (for [p (sort (:changed-files raw-diff))
                                           :let [added? (not (contains? old-files p))]]
                                       {:mutation (if added? :file-changed :doc-edited)
                                        :change (if added? :added :modified)
                                        :path p
                                        :subject (str "doc:" p)
                                        :state-hash (get new-files p)
                                        :classes (doc-subject-classes db-after p)})))
                       sosten (anchor-rows-and-certainty root db-after sha nil)
                       a-events (anchor-events db-after sosten)]
                   {:db-after db-after
                    :events (vec (concat contract-events broken-events file-events a-events))
                    :certainty (:certainty sosten)
                    :consequences (:consequences sosten)
                    :declaration-errors decl-errs
                    :reading-errors (vec (or (:reading-errors rdata) []))}))

               plan (rules/plan-actions host/host rules (:events step) (:seals st))
               results (if (and execute? (not dry-run?))
                         (mapv #(apply-action session root %) (:actions plan))
                         (:actions plan))
               next-seals (if dry-run?
                            (:seals st)
                            (into (:seals st) (:new-seals plan)))
               _ (when-not dry-run?
                   (persist-seals! root det-opts (:seal-path st) next-seals))
               now (author/now-iso)
               res {:ok true
                    :mode mode
                    :ticks (inc (:ticks st))
                    :observed-at now
                    :events (:events step)
                    :actions results
                    :skipped-seals (:skipped-seals plan)
                    :certainty (:certainty step)
                    :consequences (:consequences step)
                    :declaration-errors (:declaration-errors step)
                    :reading-errors (:reading-errors step)}]
           (swap! st-atom (fn [cur]
                            (assoc cur
                                   :sources sources
                                   :watermark new-wm
                                   :seals next-seals
                                   :baseline-sha sha
                                   :certainty (:certainty step)
                                   :consequences (:consequences step)
                                   :declaration-errors (:declaration-errors step)
                                   :reading-errors (:reading-errors step)
                                   :ticks (inc (:ticks cur))
                                   :last-tick (select-keys res [:mode :observed-at :ticks :events :actions]))))
           res))))))
