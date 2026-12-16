(ns kimun.ops.pkg
  "Ring 3 package creation and verification operations (`pkg new` / `pkg-new!`),
   writing per-ring package skeletons safely inside the project root and
   verifying the resulting manifest graph with `kimun.lib.pkg.resolver`."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.declare.interface.authoring :as authoring]
            [kimun.pkg.interface.manifest :as manifest]
            [kimun.pkg.interface.resolver :as resolver]
            [kimun.pkg.interface.scaffold :as scaffold]))

(defn find-lake-bin
  "Locates `lake` executable on PATH or `~/.elan/bin/lake`, returning path string or nil."
  []
  (let [home-lake (fs/path (System/getProperty "user.home") ".elan" "bin" "lake")]
    (cond
      (fs/which "lake") (str (fs/which "lake"))
      (fs/exists? home-lake) (str home-lake)
      :else nil)))

(defn run-lean-checks!
  "Executes `lake build` in each deduplicated `:project-dir` of `lean-projects`.
   Returns `{:ok bool :results [...] :findings [...]}`."
  [lean-projects]
  (if (empty? lean-projects)
    {:ok true :results [] :findings []}
    (if-let [lake-bin (find-lake-bin)]
      (let [results
            (mapv (fn [{:keys [pkg project-dir]}]
                    (let [p (process/shell {:dir (str project-dir)
                                            :out :string
                                            :err :string
                                            :continue true}
                                           lake-bin "build")]
                      {:pkg pkg
                       :project-dir project-dir
                       :ok (zero? (:exit p))
                       :exit (:exit p)
                       :out (str/trim (str (:out p) "\n" (:err p)))}))
                  lean-projects)
            findings (vec
                      (for [r results
                            :when (not (:ok r))]
                        {:code :pkg/lean-build-failed
                         :pkg (:pkg r)
                         :project (:project-dir r)
                         :exit (:exit r)
                         :message (str "Lean build failed for " (:pkg r) " in " (:project-dir r) ": " (:out r))}))]
        {:ok (empty? findings)
         :results results
         :findings findings})
      {:ok false
       :results []
       :findings (mapv (fn [{:keys [pkg project-dir]}]
                         {:code :pkg/lean-missing-tool
                          :pkg pkg
                          :project project-dir
                          :message "Lean 4 `lake` binary not found on PATH or ~/.elan/bin/lake"})
                       lean-projects)})))

(defn create-package!
  "Generates and writes a new package conforming to Ring `1..4` under `root`.
   Defaults target directory to `kimun/packages/<ns>/<name>` (or `:dir` inside
   `root`), writes `pkg.edn`, source, and contract test, then runs
   `resolver/check-project` on `root`. Raises `:pkg/exists` if target `pkg.edn`
   already exists unless `:force? true`."
  [root {:keys [ring id dir prefix iri quarantine? retire-when force?]}]
  (let [built (scaffold/scaffold-files {:ring ring
                                        :id id
                                        :prefix prefix
                                        :iri iri
                                        :quarantine? quarantine?
                                        :retire-when retire-when})
        sym (:id built)
        default-rel (str "kimun/packages/" (namespace sym) "/" (name sym))
        {:keys [abs rel]} (authoring/safe-project-path root (or dir default-rel) {:must-exist? false})
        manifest-file (fs/path abs "pkg.edn")]
    (when (and (not force?) (fs/exists? manifest-file))
      (err/raise :pkg/exists
                 (str "package already exists at " rel "/pkg.edn")
                 {:dir rel :id (str sym)}))
    (doseq [[sub-rel content] (sort-by key (:files built))]
      (let [dst (fs/path abs sub-rel)]
        (fs/create-dirs (fs/parent dst))
        (spit (str dst) content)))
    (let [written (vec (sort (map #(str rel "/" %) (keys (:files built)))))
          check (resolver/check-project (str root))]
      {:ok (:ok check)
       :id (str sym)
       :ring (:ring built)
       :dir rel
       :files written
       :check check})))

(defn init-plugin-repo!
  "Generates a governed standalone plugin repository (`:clj` or `:ui`) under
   `dir` (default `<cwd>/<name>`), sets executable bit on `scripts/pre-commit.sh`,
   and runs `resolver/check-project` on the generated repository root."
  [cwd {:keys [name kind dir lean? force?] :or {kind :clj lean? true}}]
  (let [built (scaffold/scaffold-plugin-repo {:name name :kind kind :lean? lean?})
        slug (:name built)
        target-dir (if dir
                     (let [p (fs/path (str dir))]
                       (if (fs/absolute? p) p (fs/path (str cwd) p)))
                     (fs/path (str cwd) slug))
        lock-file (fs/path target-dir "kimun.lock.edn")]
    (when (and (not force?) (fs/exists? lock-file))
      (err/raise :pkg/exists
                 (str "plugin repository already exists at " target-dir)
                 {:dir (str target-dir) :name slug}))
    (doseq [[sub-rel content] (sort-by key (:files built))]
      (let [dst (fs/path target-dir sub-rel)]
        (fs/create-dirs (fs/parent dst))
        (spit (str dst) content)))
    (let [precommit (fs/path target-dir "scripts" "pre-commit.sh")]
      (when (fs/regular-file? precommit)
        (try (.setExecutable (fs/file precommit) true false)
             (catch Throwable _ nil))))
    (let [check (resolver/check-project (str target-dir))]
      {:ok (:ok check)
       :name slug
       :kind (:kind built)
       :lean? (:lean? built)
       :dir (str target-dir)
       :files (vec (sort (keys (:files built))))
       :check check})))

(defn parse-ring
  "`raw` (`--ring` of `group` `sub`) as a ring in `{1 2 3 4}`, nil when absent; anything
   else is a `:cli/usage` error."
  [group sub raw]
  (when (some? raw)
    (let [r (cond
              (integer? raw) (long raw)
              (string? raw) (try (Long/parseLong (str/trim raw)) (catch Exception _ nil))
              :else nil)]
      (when-not (contains? manifest/valid-rings r)
        (err/raise :cli/usage (str "invalid --ring " (pr-str raw) "; expected 1, 2, 3, or 4")
                   {:group group :subcommand sub :ring raw}))
      r)))

(defn check-packages
  "Discovers, validates and resolves the packages under `cwd` (bundled, project and
   locked; only `ring` when given), and with `lean?` builds the Lean projects their
   governance declares. `kimun.lib.pkg.resolver/check-project` result, with the Lean
   findings and `[:governance :lean-builds]` merged in."
  [cwd ring lean?]
  (let [res (resolver/check-project cwd (cond-> {} ring (assoc :ring ring)))
        lean-res (when (and lean? (:ok res))
                   (run-lean-checks! (get-in res [:governance :lean-projects])))]
    (if lean-res
      (-> res
          (update :findings into (:findings lean-res))
          (assoc :ok (and (:ok res) (:ok lean-res)))
          (assoc-in [:governance :lean-builds] (:results lean-res)))
      res)))
