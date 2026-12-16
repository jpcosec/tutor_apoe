(ns kimun.ops.include
  "What a repo versions in git, from `kimun.include.edn` (docs/v2/13): the config, the plan of declared files, git's tracked and staged lists, the drift between them and the managed `.gitignore` block. Read-only except where the caller writes."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.declare.interface.include :as inc]))

(def ^:private managed-start "# >>> kimun include (managed) >>>")
(def ^:private managed-end "# <<< kimun include <<<")
(def include-file
  "Name of the include declaration at the root of a repo."
  "kimun.include.edn")

(defn git
  "Runs `git ARGS...` in `root`; returns `{:exit :out :err}`."
  [root args]
  (apply process/shell {:out :string :err :string :continue true :dir (str root)} "git" args))

(defn git-out
  "The stdout of `git ARGS...` in `root`; raises `:include/invalid` when git fails."
  [root args]
  (let [r (git root args)]
    (when-not (zero? (:exit r))
      (err/raise :include/invalid
                 (str "git " (str/join " " args) " failed in " root ": " (str/trim (str (:err r))))
                 {}))
    (:out r)))

(defn repo-root
  "The git top level for `ctx`; raises `:include/invalid` when outside a repo."
  [{:keys [cwd]}]
  (let [r (git cwd ["rev-parse" "--show-toplevel"])]
    (when-not (zero? (:exit r))
      (err/raise :include/invalid (str "not inside a git repository: " cwd) {:cwd (str cwd)}))
    (str/trim (str (:out r)))))

(defn- load-config
  "Parses `kimun.include.edn` at `root`; raises `:include/missing` when absent."
  [root]
  (let [f (fs/path root include-file)]
    (when-not (fs/regular-file? f)
      (err/raise :include/missing
                 (str "no " include-file " at " root "; a repo declares what it versions with one")
                 {:path (str f)}))
    (inc/parse (slurp (str f)))))

(defn- split-z
  "Splits NUL-separated string into non-empty path vector."
  [s]
  (if (str/blank? (str s)) [] (vec (remove str/blank? (str/split (str s) #"\u0000")))))

(defn git-tracked
  "Paths git tracks relative to `root`."
  [root]
  (split-z (git-out root ["ls-files" "-z"])))

(defn git-staged
  "Staged added/copied/modified/renamed paths relative to `root`."
  [root]
  (split-z (git-out root ["diff" "--cached" "--name-only" "--diff-filter=ACMR" "-z"])))

(defn- glob-dir
  "Directory prefix of `glob` before its first wildcard."
  [glob]
  (let [idxs (keep (fn [c] (str/index-of glob c)) ["*" "?"])
        idx (when (seq idxs) (apply min idxs))
        cut (if (number? idx) (subs glob 0 idx) glob)
        slash (str/last-index-of cut "/")]
    (if slash (subs cut 0 slash) "")))

(defn- workspace-files
  "Working-tree paths of `root` matching a managed glob of `cfg`."
  [root cfg]
  (let [globs (inc/managed-globs cfg)
        managed-rx (map inc/compile-glob globs)
        dirs (distinct (map #(str (fs/path root (glob-dir %))) globs))
        all (for [d dirs :when (fs/exists? d)] (fs/glob d "**"))]
    (->> all
         (mapcat identity)
         (filter fs/regular-file?)
         (map #(str (fs/relativize root (fs/absolutize %))))
         (map inc/normalize-path)
         (filter (fn [p] (some #(re-matches % p) managed-rx)))
         distinct
         (sort-by identity)
         vec)))

(defn- model-bases
  "`{model-path #{base-name}}` over `files` for descriptors declared in `cfg`."
  [root cfg files]
  (let [model-rx (map inc/compile-glob (:models cfg))]
    (into {}
          (keep (fn [p]
                  (when (some #(re-matches % p) model-rx)
                    [p (try
                         (set (:base (edn/read-string (slurp (str (fs/path root p))))))
                         (catch Exception e
                           (err/raise :include/invalid
                                      (str "cannot read model descriptor " p ": " (ex-message e))
                                      {:path p})))])))
          files)))

(defn config-plan
  "`{:root :cfg :plan :files}` for the repo of `ctx`."
  [{:keys [cwd]}]
  (let [root (repo-root {:cwd cwd})
        cfg (load-config root)
        files (workspace-files root cfg)]
    {:root root :cfg cfg :files files
     :plan (inc/plan cfg files {:model-bases (model-bases root cfg files)})}))

(defn findings-summary
  "Counts map `{finding-kind count}`."
  [findings]
  (into (sorted-map) (map (fn [[k v]] [k (count v)])) findings))

(defn managed-block
  "Managed `.gitignore` lines for `cfg`."
  [cfg]
  (let [store-path (get-in cfg [:store :path])]
    (vec
     (concat
      [managed-start]
      (when (and store-path (= :ignore (get-in cfg [:store :git])))
        [(str store-path "/")])
      (when store-path
        [(str store-path "/cache/")])
      (map #(str "!" %) (inc/managed-globs cfg))
      [managed-end]))))

(defn merge-block
  "Replaces managed block inside `.gitignore` content cleanly."
  [content block]
  (let [lines (vec (str/split-lines (str content)))
        start (first (keep-indexed #(when (= %2 managed-start) %1) lines))
        end (first (keep-indexed #(when (= %2 managed-end) %1) lines))
        body (vec block)]
    (if (and start end (<= start end))
      (str (str/join "\n" (concat (subvec lines 0 start) body (subvec lines (inc end)))) "\n")
      (let [prefix (str/replace (str content) #"\s*$" "")]
        (str (if (str/blank? prefix) "" (str prefix "\n"))
             (str/join "\n" body) "\n")))))

(defn drift
  "What disagrees between `kimun.include.edn` and git for the repo of `ctx`:
   `{:ok? :findings}` (`kimun.lib.declare.include/diff`). With `staged?` the staged
   files are compared (the pre-commit check); else the tracked files and the tree."
  [ctx staged?]
  (let [{:keys [root cfg plan files]} (config-plan ctx)
        tracked (if staged? (git-staged root) (git-tracked root))
        kinds (if staged? [:tracked-undeclared :store-tracked] [:declared-not-tracked :tracked-undeclared :declared-missing :store-tracked])
        inputs {:tracked tracked
                :files (if staged? tracked files)
                :store-documents nil}]
    (inc/diff cfg plan inputs kinds)))
