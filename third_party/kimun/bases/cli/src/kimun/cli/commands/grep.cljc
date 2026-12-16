(ns kimun.cli.commands.grep
  "The `kimun grep` command: content search over the project files (the SDK
   `grep`, `kimun.ops.sdk.grep/grep-project`), the pure-Clojure replacement
   for a consumer's `rg` call. `kimun grep PATTERN [--glob G]... [--literal]
   [--ignore-case] [--context N] [--limit N]`; the pattern is a regex unless
   `--literal`, files are the project's (git tracked plus untracked
   non-ignored, as everywhere in kimun), binary files are skipped. Read-only:
   it writes nothing and opens no session."
  (:require [clojure.string :as str]
            [kimun.cli.args :as args]
            [kimun.out.interface.out :as out]
            [kimun.ops.interface.sdk.grep :as ops-grep]))

(def spec
  "Options of the `grep` group (merged by `kimun.cli.main`): `--glob` (repeatable),
   `--literal`, `--ignore-case`, `--context N` and `--limit N`."
  {:glob        {:ref "GLOB" :desc "grep: only search files matching this glob (repeatable; kimun glob syntax)" :coerce [:string]}
   :literal     {:desc "grep: treat PATTERN as a fixed string, not a regex" :coerce :boolean}
   :ignore-case {:desc "grep: match case-insensitively" :coerce :boolean}})

(defn dispatch
  "Runs `kimun grep PATTERN ...`: `sub` is the pattern (the first positional),
   `args` any further positionals (none are taken). Answers the SDK `grep`
   result `{:matches :files-searched :truncated}` under a `grep` envelope."
  [sub args opts {:keys [cwd]}]
  (when-not (and (string? sub) (not (str/blank? sub)))
    (args/usage! "grep" sub "`kimun grep` needs a PATTERN" {:args (vec args)}))
  (when (seq args)
    (args/usage! "grep" sub "`kimun grep` takes exactly one PATTERN" {:args (vec args)}))
  (let [root (ops-grep/project-root-for cwd)
        gopts (cond-> {}
                (some? (:glob opts)) (assoc :glob (:glob opts))
                (some? (:literal opts)) (assoc :literal (boolean (:literal opts)))
                (some? (:ignore-case opts)) (assoc :ignore-case (boolean (:ignore-case opts)))
                (some? (:context opts)) (assoc :context (:context opts))
                (some? (:limit opts)) (assoc :limit (:limit opts)))]
    (out/ok "grep" {:data (ops-grep/grep-project root sub gopts)})))
