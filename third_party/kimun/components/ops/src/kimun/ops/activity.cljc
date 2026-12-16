(ns kimun.ops.activity
  "Provenance and revert for every write (K1): the single funnel `record-write!`
   through which all SDK/authoring writes pass, the activity log outside the
   working tree, and `revert!`.

   An activity is `{:id :actor :op :at :reason? :group? :reverts?
   :entries [{:path :before :after :created-dirs}]}` where `:before`/`:after`
   are `{:sha256 :git-blob}` or `:absent`. The log lives in the git ref
   `refs/kimun/activities` (one commit per activity, chained to the previous,
   its EDN plus a tree pointing at the before/after blobs) so `git gc` never
   prunes it and `git status` never sees it; with no git repository the
   fallback is `.kimun/activities/` (gitignored by project convention). There
   is no `kimun/activities.edn` file.

   Paths outside the project root are written only under external roots
   declared in `kimun.include.edn` (`:include/external-roots`) or given in
   opts; anything else raises `:write/outside-roots` and writes nothing."
  (:refer-clojure :exclude [revert!])
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [kimun.action.interface.hooks :as hooks]
            [kimun.base.interface.err :as err]
            [kimun.ports.interface.default :as host]
            [kimun.projection.interface.write :as write-seen]
            [kimun.session.interface.engine :as engine]
            [kimun.session.interface.session :as session])
  (:import [java.nio.file Files StandardCopyOption]
           [java.nio.file StandardOpenOption]))

(def ref-name
  "The git ref of the activity log, outside the working tree."
  "refs/kimun/activities")

(defn now-iso
  "This instant as an ISO-8601 string (an activity's `:at`)."
  []
  (str (java.time.Instant/now)))

(defn- git-run
  "Runs `git args` in `dir` with optional `:in` bytes/string and `:env`;
   returns `{:exit :out :err}` with `:out` bytes when `:out-bytes` is set."
  [dir args & {:keys [in env out-bytes]}]
  (try
    (let [r (-> (apply process/process (cond-> {:dir (str dir) :continue true
                                                :out (if out-bytes :bytes :string)
                                                :err :string
                                                :extra-env (merge {"GIT_OPTIONAL_LOCKS" "0"} env)}
                                         in (assoc :in in))
                       "git" args)
                deref)]
      {:exit (:exit r) :out (:out r) :err (:err r)})
    (catch java.io.IOException e {:exit -1 :out nil :err (ex-message e)})))

(defn repo-root*
  "`git rev-parse --show-toplevel` of `root`, or nil outside a repository."
  [root]
  (let [r (git-run root ["rev-parse" "--show-toplevel"])]
    (when (zero? (:exit r))
      (let [s (str/trim (or (:out r) ""))]
        (when (seq s) s)))))

(defn- real-root [root]
  (fs/real-path (fs/absolutize root)))

(defn- abs-normalized
  "Lexically normalized absolute `fs/Path` of `p` (resolving `.`/`..`)."
  [p]
  (.normalize (fs/absolutize (str p))))

(defn- canonical-abs
  "Absolute path of `p` with its existing parent real-pathed (symlink-safe
   for a not-yet-created file), as a string."
  [p]
  (let [ap (abs-normalized p)
        parent (fs/parent ap)]
    (if (and parent (fs/exists? parent))
      (str (fs/path (fs/real-path parent) (fs/file-name ap)))
      (str ap))))

(defn include-external-roots
  "The `:include/external-roots` of `<root>/kimun.include.edn`, or [] when the
   file is absent/unreadable or declares none."
  [root]
  (let [f (fs/path root "kimun.include.edn")]
    (if (fs/regular-file? f)
      (try
        (vec (map str (or (:include/external-roots (edn/read-string (slurp (str f)))) [])))
        (catch Exception _ []))
      [])))

(defn- external-root-abs
  "Canonical absolute string of external root `r` (relative to `root`)."
  [root r]
  (canonical-abs (if (fs/absolute? (fs/path (str r)))
                   (str r)
                   (str (fs/path (real-root root) (str r))))))

(defn- under?
  "True when canonical absolute string `abs` is `root` itself or under it."
  [abs root]
  (or (= abs root) (str/starts-with? abs (str root "/"))))

(defn resolve-entry
  "Resolves entry `{:path p}` against `root` and `opts`
   (`:external-roots`, `:allow-protected?`): `{:abs :path :external?}` where
   `:path` is the project-relative path inside the root or the absolute path
   outside it. Raises `:write/outside-roots` (writing nothing) for any other
   outside path, and `:path/forbidden` for an inside path through `.git`/
   `.kimun` unless `:allow-protected?`."
  [root entry {:keys [external-roots allow-protected?] :as opts}]
  (let [p (str (:path entry))
        _ (when (or (str/blank? p) (str/includes? p "\u0000"))
            (err/raise :write/outside-roots "empty or invalid write path" {:path p}))
        rroot (real-root root)
        cand (if (fs/absolute? (fs/path p))
               (canonical-abs p)
               (canonical-abs (str (fs/path rroot p))))
        croot (str rroot)]
    (if (under? cand croot)
      (let [rel (if (= cand croot)
                  ""
                  (subs cand (inc (count croot))))]
        (when (or (str/blank? rel)
                  (and (not allow-protected?)
                       (some #{".."} (str/split rel #"/"))
                       (> (count (str/split rel #"/")) 0)
                       false)
                  (and (not allow-protected?)
                       (some #{".git" ".kimun"} (str/split rel #"/"))))
          (err/raise :path/forbidden "path targets a protected directory" {:path rel}))
        {:abs (fs/path cand) :path rel :external? false})
      (let [roots (vec (concat (map #(external-root-abs root %) (or external-roots []))
                               (map #(external-root-abs root %) (include-external-roots root))))
            hit (first (filter #(under? cand %) roots))]
        (when-not hit
          (err/raise :write/outside-roots
                     (str "path `" p "` is outside the project and not under a declared external root")
                     {:path p
                      :external-roots roots}))
        {:abs (fs/path cand) :path cand :external? true :external-root hit}))))

(defn outside-project?
  "True when `path` resolves outside `root` (without raising): the routing
   test of the SDK writers."
  [root path opts]
  (try
    (:external? (resolve-entry root {:path path} opts))
    (catch clojure.lang.ExceptionInfo e
      (if (= :write/outside-roots (:type (ex-data e))) true (throw e)))))

(defn- ->bytes [x]
  (cond
    (nil? x) nil
    (bytes? x) x
    :else (.getBytes (str x) "UTF-8")))

(defn- read-bytes-if-exists [abs]
  (when (fs/regular-file? abs)
    (fs/read-all-bytes abs)))

(defn- version-of
  "The `:before`/`:after` value of `bytes` (nil = `:absent`)."
  [bs]
  (if (nil? bs)
    :absent
    {:sha256 (write-seen/content-hash bs) :git-blob nil}))

(defn- missing-ancestors
  "Ancestor directories of `abs` (from `boundary`, exclusive) that do not
   exist yet, as store-path strings."
  [boundary abs]
  (let [b (str boundary)
        parent (str (fs/parent abs))]
    (loop [cur parent out []]
      (if (or (nil? cur) (= cur b) (not (str/starts-with? cur (str b "/"))))
        out
        (if (fs/exists? cur)
          out
          (recur (str (fs/parent cur)) (conj out cur)))))))

(defn- write-bytes-atomic! [abs ^bytes bs]
  (fs/create-dirs (fs/parent abs))
  (let [tmp (fs/path (fs/parent abs) (str "." (fs/file-name abs) ".tmp-" (System/nanoTime)))]
    (try
      (Files/write (.toPath (fs/file tmp)) bs (into-array StandardOpenOption []))
      (try
        (Files/move (.toPath (fs/file tmp)) (.toPath (fs/file abs))
                    (into-array java.nio.file.CopyOption
                                [StandardCopyOption/REPLACE_EXISTING StandardCopyOption/ATOMIC_MOVE]))
        (catch Exception _
          (Files/move (.toPath (fs/file tmp)) (.toPath (fs/file abs))
                      (into-array java.nio.file.CopyOption [StandardCopyOption/REPLACE_EXISTING]))))
      (finally
        (fs/delete-if-exists tmp)))))

(defn- default-write!
  "Writes/deletes every prepared entry on disk (the funnel's own write)."
  [prepared]
  (doseq [{:keys [abs content delete?]} prepared]
    (if delete?
      (fs/delete-if-exists abs)
      (write-bytes-atomic! abs (->bytes content)))))

(defn- restore-snapshot!
  "Puts every prepared entry back to its `:before-bytes` (or deletes it) and
   removes directories the write created that are now empty."
  [prepared]
  (doseq [{:keys [abs before-bytes]} prepared]
    (try
      (if before-bytes
        (write-bytes-atomic! abs before-bytes)
        (fs/delete-if-exists abs))
      (catch Throwable _ nil)))
  (doseq [d (sort-by count > (distinct (mapcat :created-dirs prepared)))]
    (try
      (when (and (fs/directory? d) (empty? (fs/list-dir d)))
        (fs/delete d))
      (catch Throwable _ nil))))

;; ---------------------------------------------------------------------------
;; Persistence: git ref `refs/kimun/activities`, fallback `.kimun/activities/`

(defn- fallback-dir [root] (fs/path root ".kimun" "activities"))

(defn- git-mode? [root] (boolean (repo-root* root)))

(defn- hash-object!
  "Stores `bs` in `root`'s object database (`git hash-object -w`); returns the blob sha."
  [root ^bytes bs]
  (let [r (git-run root ["hash-object" "-w" "--stdin"] :in bs)]
    (when-not (zero? (:exit r))
      (err/raise :write/git-error (str "git hash-object failed: " (str/trim (str (:err r)))) {}))
    (str/trim (str (:out r)))))

(defn- commit-activity-git!
  "Commits `record` (entries' blobs already in `:before-bytes`/`:after-bytes`)
   as the next commit of `refs/kimun/activities`, chained to its previous tip.
   Returns the record with `:git-blob`s filled."
  [root record]
  (let [repo (repo-root* root)
        filled (vec (map-indexed
                     (fn [i e]
                       (cond-> e
                         (not= :absent (:before e))
                         (assoc-in [:before :git-blob] (hash-object! repo (:before-bytes e)))
                         (not= :absent (:after e))
                         (assoc-in [:after :git-blob] (hash-object! repo (:after-bytes e)))))
                     (:entries record)))
        record (assoc record :entries filled)
        record (update record :entries (fn [es] (mapv #(dissoc % :before-bytes :after-bytes) es)))
        edn-str (str (pr-str record) "\n")
        edn-blob (hash-object! repo (.getBytes edn-str "UTF-8"))]
    (let [gd (let [r (git-run repo ["rev-parse" "--git-dir"])]
               (if (zero? (:exit r))
                 (let [sv (str/trim (str (:out r)))]
                   (if (fs/absolute? (fs/path sv)) sv (str (fs/path repo sv))))
                 (str (fs/path repo ".git"))))
          lock (fs/path gd "kimun-activities.lock")]
      (write-seen/with-write-lock! lock {:timeout-ms 10000}
        (fn []
          (letfn [(attempt []
                    (let [prev-r (git-run repo ["rev-parse" "--verify" "-q" (str ref-name "^{commit}")])
                          prev (when (zero? (:exit prev-r)) (str/trim (str (:out prev-r))))
                          tmp-idx (fs/create-temp-file {:prefix "kimun-act-idx-"})]
                      (try
                        (let [env {"GIT_INDEX_FILE" (str tmp-idx)}
                              run (fn [args] (git-run repo args :env env))
                              _ (run ["read-tree" "--empty"])
                              infos (vec (concat [["activity.edn" edn-blob]]
                                                 (mapcat (fn [i e]
                                                           (cond-> []
                                                             (not= :absent (:before e))
                                                             (conj [(str "entries/" i "/before") (get-in e [:before :git-blob])])
                                                             (not= :absent (:after e))
                                                             (conj [(str "entries/" i "/after") (get-in e [:after :git-blob])])))
                                                         (range) filled)))
                              _ (doseq [[path sha] infos]
                                  (let [r (run ["update-index" "--add" "--cacheinfo" (str "100644," sha "," path)])]
                                    (when-not (zero? (:exit r))
                                      (err/raise :write/git-error
                                                 (str "git update-index " path " failed: " (str/trim (str (:err r)))) {}))))
                              tree-r (run ["write-tree"])
                              _ (when-not (zero? (:exit tree-r))
                                  (err/raise :write/git-error (str "git write-tree failed: " (str/trim (str (:err tree-r)))) {}))
                              tree (str/trim (str (:out tree-r)))
                              cenv {"GIT_AUTHOR_NAME" "kimun"
                                    "GIT_AUTHOR_EMAIL" "kimun@localhost"
                                    "GIT_COMMITTER_NAME" "kimun"
                                    "GIT_COMMITTER_EMAIL" "kimun@localhost"
                                    "GIT_AUTHOR_DATE" (str (:at record))
                                    "GIT_COMMITTER_DATE" (str (:at record))}
                              cargs (cond-> ["commit-tree" tree]
                                      prev (into ["-p" prev])
                                      true (into ["-m" (str "kimun activity " (:id record) " (" (name (or (:op record) :write)) ")")]))
                              cr (git-run repo cargs :env cenv)
                              _ (when-not (zero? (:exit cr))
                                  (err/raise :write/git-error (str "git commit-tree failed: " (str/trim (str (:err cr)))) {}))
                              new-commit (str/trim (str (:out cr)))
                              ur (git-run repo (if prev
                                                 ["update-ref" ref-name new-commit prev]
                                                 ["update-ref" ref-name new-commit]))]
                          (when (zero? (:exit ur))
                            ::done))
                        (finally
                          (fs/delete-if-exists tmp-idx)))))]
            (loop [n 0]
              (if (= ::done (attempt))
                record
                (if (< n 3)
                  (recur (inc n))
                  (err/raise :write/git-error (str "could not update " ref-name) {}))))))))))

(defn- commit-activity-fallback!
  "Stores `record` under `.kimun/activities/<id>/` with its blobs, appending
   the id to `index.edn` (the chronological order) under the activities lock."
  [root record]
  (let [dir (fallback-dir root)
        lock (fs/path root ".kimun" "activities.lock")]
    (write-seen/with-write-lock! lock {:timeout-ms 10000}
      (fn []
        (let [adir (fs/path dir (str (:id record)))]
          (fs/create-dirs (fs/path adir "entries"))
          (doseq [[i e] (map-indexed vector (:entries record))]
            (when (some? (:before-bytes e))
              (fs/write-bytes (fs/path adir "entries" (str i "-before")) (:before-bytes e)))
            (when (some? (:after-bytes e))
              (fs/write-bytes (fs/path adir "entries" (str i "-after")) (:after-bytes e))))
          (let [clean (update record :entries (fn [es] (mapv #(dissoc % :before-bytes :after-bytes) es)))]
            (fs/write-bytes (fs/path adir "activity.edn") (.getBytes (str (pr-str clean) "\n") "UTF-8"))
            (let [idx-file (fs/path dir "index.edn")
                  idx (if (fs/regular-file? idx-file)
                        (try (edn/read-string (slurp (str idx-file))) (catch Exception _ []))
                        [])
                  idx' (conj (vec idx) (str (:id record)))]
              (fs/write-bytes idx-file (.getBytes (str (pr-str idx') "\n") "UTF-8")))
            clean))))))

(defn- commit-activity!
  "Persists `record` in the log (git mode or fallback) and returns the stored record."
  [root record]
  (if (git-mode? root)
    (commit-activity-git! root record)
    (commit-activity-fallback! root record)))

(defn read-activities
  "Every activity of `root`'s log, oldest first: from `refs/kimun/activities`
   in a git repository, from `.kimun/activities/index.edn` otherwise. [] when
   there is no log yet."
  [root]
  (if (git-mode? root)
    (let [repo (repo-root* root)
          r (git-run repo ["rev-list" "--reverse" ref-name])]
      (if (zero? (:exit r))
        (vec (keep (fn [commit]
                     (let [s (git-run repo ["show" (str commit ":activity.edn")])]
                       (when (zero? (:exit s))
                         (try (edn/read-string (:out s)) (catch Exception _ nil)))))
                   (remove str/blank? (str/split-lines (str (:out r))))))
        []))
    (let [dir (fallback-dir root)
          idx-file (fs/path dir "index.edn")]
      (if (fs/regular-file? idx-file)
        (vec (keep (fn [id]
                     (let [f (fs/path dir (str id) "activity.edn")]
                       (when (fs/regular-file? f)
                         (try (edn/read-string (slurp (str f))) (catch Exception _ nil)))))
                   (try (edn/read-string (slurp (str idx-file))) (catch Exception _ []))))
        []))))

(defn blob-bytes
  "The recoverable bytes of entry `idx`'s `version` (`:before`/`:after`) of
   `record` in `root`, or nil when that version is `:absent`."
  [root record idx version]
  (let [e (nth (:entries record) idx)
        v (get e version)]
    (when (not= :absent v)
      (if-let [sha (:git-blob v)]
        (let [r (git-run root ["cat-file" "blob" sha] :out-bytes true)]
          (when-not (zero? (:exit r))
            (err/raise :write/git-error (str "git cat-file blob " sha " failed") {}))
          (:out r))
        (let [f (fs/path (fallback-dir root) (str (:id record)) "entries"
                         (str idx (when (= :before version) "-before") (when (= :after version) "-after")))]
          (when (fs/regular-file? f)
            (fs/read-all-bytes f)))))))

(defn reverted-set
  "The set of activity ids currently reverted: an id appears when a revert
   activity reverted it and that revert has not itself been reverted (in
   chronological application)."
  [acts]
  (let [by-id (into {} (map (juxt :id identity)) acts)]
    (:reverted
     (reduce (fn [{:keys [reverted]} act]
               (let [targets (:reverts act)
                     unrevert (into #{} (mapcat :reverts) (keep by-id targets))]
                 {:reverted (-> reverted
                                (into targets)
                                (into (remove #(contains? (set targets) %) unrevert)))}))
             {:reverted #{}}
             acts))))

(defn filter-activities
  "The activities of `root` matching `opts` (`:group :actor :path :since` —
   `:since` an ISO instant string, inclusive), oldest first."
  [root opts]
  (let [{:keys [group actor path since]} opts
        path-s (when (some? path) (str path))]
    (vec (filter (fn [a]
                   (and (or (nil? group) (= (str group) (some-> (:group a) str)))
                        (or (nil? actor) (= (str actor) (str (:actor a))))
                        (or (nil? path-s) (boolean (some #(= path-s (str (:path %))) (:entries a))))
                        (or (nil? since) (not (neg? (compare (str (:at a)) (str since)))))))
                 (read-activities root)))))

(defn activity
  "The activity `id` of `root`'s log; raises `:write/not-found` when absent."
  [root id]
  (or (first (filter #(= (str id) (str (:id %))) (read-activities root)))
      (err/raise :write/not-found (str "no activity `" id "`") {:id (str id)})))

(defn- fire-after-activity!
  "Fires `:after-activity` hooks for `act`: the caller's
   `:after-activity-fn`, or the hooks of `:db` run through `:execute`
   (transacted into `:session` when given). Returns the hook answers."
  [act {:keys [after-activity-fn db execute session]}]
  (cond
    after-activity-fn (vec (or (after-activity-fn act) []))
    (and db execute)
    (let [results (mapv (fn [hook]
                          (hooks/run! db hook {:type :after-activity :subject (:id act)}
                                      {:execute execute :host host/host}))
                        (hooks/select db :after-activity))]
      (when (and session (seq results))
        (when-let [ops (seq (hooks/session-ops results))]
          (session/transact! session ops)))
      results)
    :else []))

(defn mirror-activity!
  "Mirrors `act` as a `prov:Activity` in `session`'s engine (when it has one):
   the existing `engine/prov-activity` record plus `:activity-id`/`:op`/
   `:group`/`:reverts`. Returns the prov record or nil."
  [session act]
  (when-let [eng (and session (:engine @(:state session)))]
    (let [paths (mapv (comp str :path) (:entries act))
          asserted (vec (keep (fn [e] (when (not= :absent (:after e)) (str (:path e)))) (:entries act)))
          used (into {} (keep (fn [e]
                                (when (map? (:before e))
                                  [(str (:path e)) (:sha256 (:before e))])))
                                (:entries act))
          prov (engine/prov-activity host/host
                                     {:actor (:actor act)
                                      :at (:at act)
                                      :retract-sources paths
                                      :asserted-ids asserted
                                      :used-hashes used})]
      (engine/apply-delta! eng {:activity (cond-> prov
                                            true (assoc :activity-id (:id act) :op (:op act) :kind :activity)
                                            (:group act) (assoc :group (:group act))
                                            (seq (:reverts act)) (assoc :reverts (vec (:reverts act))))})
      prov)))

(defn rebuild-mirror!
  "Rebuilds the prov-activity mirror of `session`'s engine from `root`'s log:
   every activity not already mirrored (by `:activity-id`) is applied. Called
   on every reload. Returns the number of activities added."
  [root session]
  (if-let [eng (and session (:engine @(:state session)))]
    (let [have (into #{} (keep :activity-id) (engine/list-activities eng))
          missing (remove #(contains? have (str (:id %))) (read-activities root))]
      (doseq [act missing]
        (mirror-activity! session act))
      (count missing))
    0))

;; ---------------------------------------------------------------------------
;; The funnel

(defn record-write!
  "The one funnel for every write: resolves and snapshots `entries`
   (`[{:path :content :delete? :expected-hash}]`, `:content` a string or
   bytes), performs the write, stores both versions and commits one activity.

   `opts`: `:op` (e.g. `:write-file!`), `:actor`, `:reason`, `:group`,
   `:reverts`, `:external-roots`, `:session` (prov mirror + hooks),
   `:after-activity-fn`, `:db`/`:execute` (hook firing without a session),
   `:allow-protected?`, and:

   - `:write-fn` `(fn [prepared] result)`: performs the actual writes instead
     of the default atomic write (the SDK wraps its guarded authoring call so
     declarations/hooks/merge checks still run inside the funnel); the funnel
     snapshots before/after from disk around it and returns its result merged
     with `:activity`;
   - `:validate` `(fn [] _)`: runs after the write, before the activity is
     committed; when it raises, the before-state is restored, created dirs
     are removed and the error propagates (nothing is recorded).

   An entry whose content does not change is left out of the activity; when
   nothing changes no activity is committed (`:activity nil`). The answer is
   the write's result (or `{:ok true}`) plus `:activity`, the committed
   record. Outside paths not under a declared external root raise
   `:write/outside-roots` before anything is written."
  [root entries opts]
  (let [opts (or opts {})
        prepared (mapv (fn [e]
                         (let [r (resolve-entry root e opts)
                               before-bytes (read-bytes-if-exists (:abs r))]
                           (when (and (some? (:expected-hash e))
                                      (not= (str (:expected-hash e))
                                            (when before-bytes (write-seen/content-hash before-bytes))))
                             (err/raise :authoring/conflict
                                        (str "file changed on disk since it was read: " (:path r))
                                        {:path (:path r) :expected (str (:expected-hash e))
                                         :actual (when before-bytes (write-seen/content-hash before-bytes))}))
                           (assoc r
                                  :content (when-not (:delete? e) (:content e))
                                  :delete? (boolean (:delete? e))
                                  :before-bytes before-bytes
                                  :created-dirs (vec (sort (missing-ancestors (if (:external? r)
                                                                                 (:external-root r)
                                                                                 (str (real-root root)))
                                                                               (:abs r)))))))
                       entries)
        write-fn (:write-fn opts)]
    (let [result-box (atom nil)]
      (try
        (reset! result-box (if write-fn (write-fn prepared) (do (default-write! prepared) {:ok true})))
        (when-let [validate (:validate opts)]
          (validate))
        (catch Throwable t
          (restore-snapshot! prepared)
          (throw t)))
      (let [with-after (mapv (fn [p]
                               (let [after-bytes (if (:delete? p)
                                                   nil
                                                   (read-bytes-if-exists (:abs p)))]
                                 (assoc p :after-bytes after-bytes)))
                             prepared)
            changed (vec (filter (fn [p]
                                   (not= (when (:before-bytes p) (write-seen/content-hash (:before-bytes p)))
                                         (when (:after-bytes p) (write-seen/content-hash (:after-bytes p)))))
                                 with-after))]
        (if (empty? changed)
          (assoc (or @result-box {:ok true}) :activity nil)
          (let [id (str (java.util.UUID/randomUUID))
                record (cond-> {:id id
                                :actor (str (or (:actor opts) "kimun"))
                                :op (keyword (or (:op opts) :write))
                                :at (now-iso)
                                :entries (mapv (fn [p]
                                                 {:path (:path p)
                                                  :before (version-of (:before-bytes p))
                                                  :after (version-of (:after-bytes p))
                                                  :created-dirs (vec (:created-dirs p))
                                                  :before-bytes (:before-bytes p)
                                                  :after-bytes (:after-bytes p)})
                                               changed)}
                         (:reason opts) (assoc :reason (str (:reason opts)))
                         (:group opts) (assoc :group (str (:group opts)))
                         (seq (:reverts opts)) (assoc :reverts (vec (map str (:reverts opts)))))
                stored (commit-activity! root record)]
            (fire-after-activity! stored opts)
            (when (:session opts)
              (mirror-activity! (:session opts) stored))
            (assoc (or @result-box {:ok true}) :activity stored)))))))

(defn delete-file!
  "Deletes `path` under `root` (or under a declared external root) through
   `record-write!`; deleting a missing file writes nothing and answers
   `:activity nil`. `opts` as in `record-write!`."
  [root path opts]
  (record-write! root [{:path path :delete? true}] (assoc opts :op :delete-file!)))

;; ---------------------------------------------------------------------------
;; Revert

(defn- disk-version [abs]
  (if-let [bs (read-bytes-if-exists abs)]
    {:sha256 (write-seen/content-hash bs)}
    :absent))

(defn- same-version? [a b]
  (cond
    (and (= :absent a) (= :absent b)) true
    (and (map? a) (map? b)) (= (:sha256 a) (:sha256 b))
    :else false))

(defn- lines-of [^bytes bs]
  (if bs
    (vec (str/split (String. bs "UTF-8") #"\n" -1))
    []))

(defn unified-diff
  "A unified diff (one hunk) of `expected` lines to `actual` lines, labelled
   `a/<path>`/`b/<path>`."
  [path expected-lines actual-lines]
  (let [n (count expected-lines)
        m (count actual-lines)
        ;; LCS lengths over suffixes
        lcs (reduce (fn [table i]
                      (reduce (fn [t j]
                                (assoc-in t [i j]
                                          (if (= (nth expected-lines i) (nth actual-lines j))
                                            (inc (get-in t [(inc i) (inc j)] 0))
                                            (max (get-in t [(inc i) j] 0) (get-in t [i (inc j)] 0)))))
                              table
                              (range (dec m) -1 -1)))
                    (vec (repeat (inc n) (vec (repeat (inc m) 0))))
                    (range (dec n) -1 -1))
        ops (loop [i 0 j 0 out []]
              (cond
                (and (< i n) (< j m) (= (nth expected-lines i) (nth actual-lines j)))
                (recur (inc i) (inc j) (conj out (str " " (nth expected-lines i))))

                (< j m)
                (if (or (= i n) (>= (get-in lcs [(inc i) j] 0) (get-in lcs [i (inc j)] 0)))
                  (recur i (inc j) (conj out (str "+" (nth actual-lines j))))
                  (recur (inc i) j (conj out (str "-" (nth expected-lines i)))))

                (< i n) (recur (inc i) j (conj out (str "-" (nth expected-lines i))))
                :else out))]
    (str/join "\n"
              (concat [(str "--- a/" path) (str "+++ b/" path)
                       (str "@@ -1," n " +1," m " @@")]
                      ops))))

(defn- resolve-targets
  "The activities `target` names (an id, a seq of ids, or `{:group g}`),
   oldest first; raises `:write/not-found` for an unknown id."
  [root target]
  (let [acts (read-activities root)]
    (cond
      (string? target) [(activity root target)]
      (keyword? target) [(activity root (name target))]
      (map? target)
      (let [g (:group target)]
        (when (nil? g)
          (err/raise :write/bad-target "revert! map target needs {:group g}" {:target (pr-str target)}))
        (vec (filter #(= (str g) (some-> (:group %) str)) acts)))

      (sequential? target)
      (mapv (fn [id] (or (first (filter #(= (str id) (str (:id %))) acts))
                         (err/raise :write/not-found (str "no activity `" id "`") {:id (str id)})))
            target)

      :else (err/raise :write/bad-target (str "revert! target must be an id, ids or {:group g}, got " (pr-str target)) {}))))

(defn revert!
  "Reverts the activity (ids), list of activities, or `{:group g}` named by
   `target`, LIFO. Validates every entry first — the current state must equal
   each `:after` (an `:after :absent` that now exists conflicts too, its diff
   against empty) — and on any mismatch raises `:write/conflict` with a
   unified diff per file, `:data {:conflicts [{:path :diff}]}`, writing
   nothing. Otherwise restores the `:before` content (or deletes) atomically
   under the save-documents lock, removes emptied `:created-dirs` deepest
   first, and records the revert itself as an activity with `:reverts`.
   Reverting an already-reverted activity writes nothing and answers
   `{:status :already-reverted :already-reverted [ids] :reverted []}`.
   Answer: `{:reverted [ids] :activity act}`."
  [root target opts]
  (let [opts (or opts {})
        acts (read-activities root)
        targets (resolve-targets root target)
        reverted (reverted-set acts)
        todo (vec (filter #(not (contains? reverted (:id %)) ) targets))
        skipped (vec (remove #(contains? (set (map :id todo)) (:id %)) targets))]
    (if (empty? todo)
      {:status :already-reverted
       :already-reverted (mapv :id targets)
       :reverted []}
      (let [ordered (reverse todo)
            ;; simulate per path through LIFO order
            sim (atom {})
            conflicts (atom [])
            plans (atom [])]
        (doseq [act ordered]
          (doseq [[idx e] (map-indexed vector (:entries act))]
            (let [r (resolve-entry root {:path (:path e)} opts)
                  abs (:abs r)
                  store-path (:path r)
                  cur (if (contains? @sim store-path)
                        (get @sim store-path)
                        (disk-version abs))
                  expected (:after e)]
              (when-not (same-version? expected cur)
                (let [exp-bytes (blob-bytes root act idx :after)
                      act-bytes (read-bytes-if-exists abs)]
                  (swap! conflicts conj
                         {:path store-path
                          :activity (:id act)
                          :diff (unified-diff store-path
                                              (lines-of exp-bytes)
                                              (lines-of act-bytes))})))
              (swap! sim assoc store-path (:before e))
              (swap! plans conj {:act act :idx idx :abs abs :path store-path :entry e}))))
        (when (seq @conflicts)
          (err/raise :write/conflict
                     (str "cannot revert: current state differs from the recorded :after of "
                          (count @conflicts) " file(s); nothing was written")
                     {:conflicts (vec @conflicts)}))
        ;; apply atomically under the save-documents lock
        (let [lock (fs/path root ".kimun" "write.lock")
              by-path (reduce (fn [m {:keys [act idx abs path entry]}]
                                (assoc m path {:abs abs :entry entry :act act :idx idx}))
                              {}
                              ;; `plans` is LIFO; per path the last write wins,
                              ;; which is the oldest activity's :before
                              @plans)]
          (write-seen/with-write-lock! lock {:timeout-ms (get opts :timeout-ms 10000)}
            (fn []
              (doseq [[_ {:keys [abs entry act idx]}] by-path]
                (let [bs (blob-bytes root act idx :before)]
                  (if (nil? bs)
                    (fs/delete-if-exists abs)
                    (write-bytes-atomic! abs bs))))
              (doseq [d (sort-by count > (distinct (mapcat (comp :created-dirs :entry) (vals by-path))))]
                (try
                  (when (and (fs/directory? d) (empty? (fs/list-dir d)))
                    (fs/delete d))
                  (catch Throwable _ nil)))))
          (let [ids (mapv :id ordered)
                ;; the revert's own entries: from the recorded :after state to :before
                ;; Build the revert record directly from snapshots: before = :after
                ;; of the originals (per path, the newest), after = :before (oldest).
                paths-order (distinct (map :path @plans))
                record-entries
                (vec (for [path paths-order
                           :let [es (filterv #(= path (:path %)) @plans)
                                 newest (first es)
                                 oldest (last es)
                                 after-bs (blob-bytes root (:act oldest) (:idx oldest) :before)
                                 before-bs (blob-bytes root (:act newest) (:idx newest) :after)]]
                       {:path path
                        :before (version-of before-bs)
                        :after (version-of after-bs)
                        :created-dirs (vec (distinct (mapcat (comp :created-dirs :entry) es)))
                        :before-bytes before-bs
                        :after-bytes after-bs}))]
            (let [record (cond-> {:id (str (java.util.UUID/randomUUID))
                                  :actor (str (or (:actor opts) "kimun"))
                                  :op :revert
                                  :at (now-iso)
                                  :reverts ids
                                  :entries record-entries}
                           (:reason opts) (assoc :reason (str (:reason opts)))
                           (:group opts) (assoc :group (str (:group opts))))
                  stored (commit-activity! root record)]
              (fire-after-activity! stored opts)
              (when (:session opts)
                (mirror-activity! (:session opts) stored))
              {:status :reverted
               :reverted ids
               :already-reverted (mapv :id skipped)
               :activity stored})))))))
