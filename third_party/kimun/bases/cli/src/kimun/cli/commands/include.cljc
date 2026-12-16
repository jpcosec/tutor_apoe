(ns kimun.cli.commands.include
  "The `kimun include` group (docs/v2/13): a repo's `kimun.include.edn` declares
   what Kimun declarations/documents the repo versions in git. `check` diffs
   `kimun.include.edn` against git and the working tree without opening any
   legacy store; `gitignore` maintains the managed `.gitignore` block; `hook`
   installs the pre-commit check."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [kimun.out.interface.out :as out]
            [kimun.base.interface.err :as err]
            [kimun.ops.interface.include :as ops-include]))

(def spec
  "Options of the `include` group (merged by `kimun.cli.main`)."
  {:staged    {:desc "Check the staged set instead of the whole index (pre-commit)" :coerce :boolean}
   :write     {:desc "Write the managed block into .gitignore (default: print it)" :coerce :boolean}
   :install   {:desc "Install the pre-commit hook" :coerce :boolean}
   :uninstall {:desc "Remove the pre-commit hook" :coerce :boolean}})

(def ^:private hook-marker "# kimun include hook (managed)")
(def ^:private hook-prev "pre-commit.kimun-prev")
(defn- no-args!
  "Rejects unexpected positional args on `include` subcommands."
  [args sub]
  (when (seq args)
    (err/raise :cli/usage (str "`include " sub "` takes no positional arguments") {:group "include" :subcommand sub})))

(defn check
  "`include check [--staged]`: diffs `kimun.include.edn` against ops-include/git and the working
   tree without opening a legacy store. Fails `:include/drift` (exit 3) on findings."
  [args opts ctx]
  (no-args! args "check")
  (let [staged? (:staged opts)
        {:keys [ok? findings]} (ops-include/drift ctx staged?)]
    (if ok?
      (out/ok "include check" {:data {:ok true :staged? (boolean staged?) :findings (ops-include/findings-summary findings)}})
      (out/failure :include/drift
                   (str "the declaration and ops-include/git disagree: "
                        (str/join ", " (map (fn [[k v]] (str (count v) " " (name k))) (remove (comp empty? val) findings))))
                   {:staged? (boolean staged?) :findings (ops-include/findings-summary findings) :paths findings}
                   3))))

(defn gitignore
  "`include gitignore [--write]`: prints or updates the managed `.gitignore` block."
  [args opts ctx]
  (no-args! args "gitignore")
  (let [{:keys [root cfg]} (ops-include/config-plan ctx)
        block (ops-include/managed-block cfg)
        f (fs/path root ".gitignore")
        existing (if (fs/regular-file? f) (slurp (str f)) "")]
    (when (:write opts) (spit (str f) (ops-include/merge-block existing block)))
    (out/ok "include gitignore" {:data {:path ".gitignore"
                                        :written? (boolean (:write opts))
                                        :block (str/join "\n" block)
                                        :lines block}})))

(defn- hook-path
  "Path to ops-include/git's `hooks/pre-commit` for `root`."
  [root]
  (let [p (str/trim (ops-include/git-out root ["rev-parse" "--git-path" "hooks/pre-commit"]))]
    (str (if (fs/absolute? p) p (fs/path root p)))))

(defn- prev-path
  "Backup path for a chained pre-existing hook."
  [hp]
  (str hp ".kimun-prev"))

(defn- hook-script
  "Shell script for the managed pre-commit hook.

   The script runs under `/bin/sh`, so it calls `git`, not this namespace's alias: it used to
   interpolate `ops-include/git` (the Clojure alias) as if it were a command, and the hook then
   failed with `ops-include/git: not found` and, with `set -e`, blocked every commit
   (probed 2026-12-13)."
  []
  (str "#!/bin/sh\n"
       hook-marker "\n"
       "# Managed by `kimun include hook`: rejects staged changes that drift from " ops-include/include-file ".\n"
       "set -e\n"
       "root=\"$(git rev-parse --show-toplevel)\"\n"
       "# The checkout keeps `bin/kimun`; any other project has `kimun` on PATH or KIMUN_BIN.\n"
       "if [ -x \"$root/bin/kimun\" ]; then bin=\"$root/bin/kimun\"; else\n"
       "  bin=\"${KIMUN_BIN:-$(command -v kimun || true)}\"\n"
       "fi\n"
       "if [ -z \"$bin\" ]; then echo \"kimun include hook: no kimun on PATH and KIMUN_BIN is unset\" >&2; exit 1; fi\n"
       "\"$bin\" include check --staged\n"
       "prev=\"$(git rev-parse --git-path hooks/" hook-prev ")\"\n"
       "if [ -x \"$prev\" ]; then exec \"$prev\" \"$@\"; fi\n"))

(defn- executable?
  "True when `p` is an executable regular file."
  [p]
  (and (fs/regular-file? p) (fs/executable? p)))

(defn- install-hook!
  "Installs the managed pre-commit hook in `root`, chaining any existing foreign hook."
  [root]
  (let [hp (hook-path root)
        content (when (fs/regular-file? hp) (slurp hp))
        prev (prev-path hp)]
    (when (and content (not (str/includes? content hook-marker)))
      (when (fs/exists? prev)
        (err/raise :include/invalid (str "cannot chain the existing hook: " prev " already exists") {:path prev}))
      (when-not (executable? hp)
        (err/raise :include/invalid (str "cannot chain " hp ": it is not an executable regular file") {:path hp}))
      (fs/copy hp prev)
      (fs/set-posix-file-permissions prev "rwxr-xr-x"))
    (some-> (fs/parent hp) fs/create-dirs)
    (spit hp (hook-script))
    (fs/set-posix-file-permissions hp "rwxr-xr-x")
    (out/ok "include hook" {:data {:path hp :installed true :chained (fs/exists? prev)}})))

(defn- uninstall-hook!
  "Removes the managed pre-commit hook from `root` and restores any chained hook."
  [root]
  (let [hp (hook-path root)
        prev (prev-path hp)
        ours? (and (fs/regular-file? hp) (str/includes? (slurp hp) hook-marker))]
    (cond
      (not (fs/exists? hp)) (out/ok "include hook" {:data {:path hp :installed false :restored false}})
      (not ours?) (out/ok "include hook" {:data {:path hp :installed false :ours? false
                                                 :note "the existing pre-commit hook is not managed by kimun; left untouched"}})
      :else (do (fs/delete hp)
                (if (fs/exists? prev)
                  (do (fs/move prev hp {:replace-existing true})
                      (out/ok "include hook" {:data {:path hp :installed false :restored true}}))
                  (out/ok "include hook" {:data {:path hp :installed false :restored false}}))))))

(defn hook
  "`include hook --install|--uninstall`: installs or removes the pre-commit hook."
  [args opts ctx]
  (no-args! args "hook")
  (let [root (ops-include/repo-root ctx)
        inst (:install opts)
        uninst (:uninstall opts)]
    (when (= (boolean inst) (boolean uninst))
      (err/raise :cli/usage "pass one of --install or --uninstall" {:group "include" :subcommand "hook"}))
    (if inst (install-hook! root) (uninstall-hook! root))))

(def commands
  "Subcommand name -> handler fn `(fn [args opts ctx] envelope)`."
  {"check" check
   "gitignore" gitignore
   "hook" hook})

(defn dispatch
  "Runs subcommand `sub` of the `include` group (`check`, `gitignore`, or `hook`)."
  [sub args opts ctx]
  (if-let [f (get commands sub)]
    (f (vec args) opts ctx)
    (out/failure :cli/usage
                 (str (if sub (str "unknown subcommand `include " sub "`") "missing subcommand for `include`")
                      "; expected one of: " (str/join ", " (sort (keys commands))))
                 {:group "include" :subcommand sub :known (vec (sort (keys commands)))}
                 6)))
