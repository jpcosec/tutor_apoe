(ns kimun.cli.commands.pkg
  "The `kimun pkg` command group: `check` (validate `pkg.edn` manifests,
   ring monotonicity, topological order `1 -> 2 -> 3 -> 4`, and entry hashes)
   and `list` (list resolved packages, optionally filtered by `--ring N`)."
  (:require [clojure.string :as str]
            [kimun.cli.args :as cli-args]
            [kimun.out.interface.out :as out]
            [kimun.ops.interface.pkg :as ops-pkg]))

(defn- parse-ring-opt
  "Validates optional `--ring` option as an integer in `{1 2 3 4}`."
  [sub opts]
  (ops-pkg/parse-ring "pkg" sub (:ring opts)))

(defn check-cmd
  "`pkg check [--ring N] [--lean]`: discovers, validates, and resolves all packages
   under `cwd` across bundled, project, and locked origins, plus optional Lean builds."
  [_args opts {:keys [cwd]}]
  (let [r (parse-ring-opt "check" opts)
        final-res (ops-pkg/check-packages cwd r (boolean (:lean opts)))]
    (if (:ok final-res)
      (out/ok "pkg check" {:data final-res})
      (out/failure :pkg/check-failed
                   (str (count (:findings final-res)) " package violation(s) found")
                   final-res
                   1))))

(defn list-cmd
  "`pkg list [--ring N]`: lists discovered packages in topological ring order."
  [args opts {:keys [cwd]}]
  (when (seq args)
    (cli-args/usage! "pkg" "list" (str "`pkg list` takes no arguments, got " (pr-str (vec args))) {:args (vec args)}))
  (let [r (parse-ring-opt "list" opts)
        res (ops-pkg/check-packages cwd r false)]
    (if (:ok res)
      (out/ok "pkg list"
              {:data {:count (count (:packages res))
                      :ring-filter r
                      :by-ring (:by-ring res)
                      :by-origin (:by-origin res)
                      :order (:order res)
                      :packages (:packages res)}})
      (out/failure :pkg/check-failed
                   (str (count (:findings res)) " package violation(s) found")
                   res
                   1))))

(defn new-cmd
  "`pkg new --ring <1|2|3|4> <id>`: generates a per-ring package skeleton
   (`pkg.edn`, starter source, and executable contract test) under `--dir` or
   `kimun/packages/<ns>/<name>` and verifies it with `pkg check`."
  [args opts {:keys [cwd]}]
  (let [r (parse-ring-opt "new" opts)
        _ (when-not r
            (cli-args/usage! "pkg" "new" "option --ring <1|2|3|4> is required" {}))
        _ (when (empty? args)
            (cli-args/usage! "pkg" "new" "missing package id `<ns>/<name>`" {}))
        _ (when (> (count args) 1)
            (cli-args/usage! "pkg" "new" (str "expected single package id, got " (pr-str args)) {:args args}))
        res (ops-pkg/create-package! cwd {:ring r
                                          :id (first args)
                                          :dir (:dir opts)
                                          :prefix (:prefix opts)
                                          :iri (:iri opts)
                                          :quarantine? (boolean (:quarantine opts))
                                          :retire-when (:retire-when opts)
                                          :force? (boolean (:overwrite opts))})]
    (out/ok "pkg new" {:data res})))

(defn init-cmd
  "`pkg init <name> [--kind clj|ui] [--dir DIR] [--no-lean]`: generates a complete
   governed plugin repository skeleton (`packages/`, `kimun.lock.edn`, `formal/lean/`,
   CI, pre-commit hook, and `AGENTS.md`)."
  [args opts {:keys [cwd]}]
  (when (empty? args)
    (cli-args/usage! "pkg" "init" "missing plugin name `<name>`" {}))
  (when (> (count args) 1)
    (cli-args/usage! "pkg" "init" (str "expected single plugin name, got " (pr-str args)) {:args args}))
  (let [res (ops-pkg/init-plugin-repo! cwd {:name (first args)
                                            :kind (or (:kind opts) :clj)
                                            :dir (:dir opts)
                                            :lean? (not (:no-lean opts))
                                            :force? (boolean (:overwrite opts))})]
    (out/ok "pkg init" {:data res})))

(def spec
  "Options of the `pkg` command group."
  {:ring        {:ref "N" :desc "Filter packages or target ring (1-4)"}
   :lean        {:desc "Execute Lean 4 builds (`lake build`) required by :governance" :coerce :boolean}
   :kind        {:ref "KIND" :desc "Plugin repo template kind: clj (default) or ui (pkg init)"}
   :no-lean     {:desc "Omit formal/lean proof module from pkg init scaffold" :coerce :boolean}
   :dir         {:ref "DIR" :desc "Target directory (pkg new / pkg init)"}
   :prefix      {:ref "PREFIX" :desc "Default namespace prefix (Ring 1 pkg new)"}
   :iri         {:ref "IRI" :desc "Namespace IRI (Ring 1 pkg new)"}
   :quarantine  {:desc "Mark generated Ring 4 package with :quarantine? true" :coerce :boolean}
   :retire-when {:ref "CRITERIA" :desc "Required retirement condition when --quarantine is set"}
   :overwrite   {:desc "Overwrite existing generated files (pkg new / pkg init)" :coerce :boolean}})

(def commands
  "Subcommand name -> command fn `(fn [args opts ctx] envelope)`."
  {"check" check-cmd
   "list" list-cmd
   "new" new-cmd
   "init" init-cmd})

(defn dispatch
  "Runs subcommand `sub` of `pkg` (`check`, `list`, `new`, or `init`)."
  [sub args opts ctx]
  (if-let [f (get commands sub)]
    (f (vec args) opts ctx)
    (out/failure :cli/usage
                 (str (if sub (str "unknown subcommand `pkg " sub "`") "missing subcommand for `pkg`")
                      "; expected one of: " (str/join ", " (sort (keys commands))))
                 {:group "pkg" :subcommand sub :known (vec (sort (keys commands)))}
                 6)))
