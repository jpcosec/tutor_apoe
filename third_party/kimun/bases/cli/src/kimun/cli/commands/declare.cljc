(ns kimun.cli.commands.declare
  "The `kimun declare` group: option table, dispatch and answers. The operations are
   `kimun.ops.declare`; every command is `(fn [args opts ctx] envelope)`, `ctx` being
   `{:env env :cwd cwd}`."
  (:require [clojure.string :as str]
            [kimun.cli.args :as args]
            [kimun.out.interface.out :as out]
            [kimun.ops.interface.declare :as ops]))

(def spec
  "Options of the `declare` group (merged by `kimun.cli.main`): `--context`,
   `--to`, `--path`, `--by`, `--entry`, `--exact`, `--proposition`,
   `--declared-only`, and `--check`."
  {:to {:ref "FILE" :desc "declare add/remove: declaration file under the project to append to or remove a form from"}
   :path {:ref "PATH" :desc "declare about: project file path relative to working directory"}
   :context {:ref "NAME" :desc "declare add: create the file given by --to with (ns NAME) when it does not exist"}
   :by {:ref "NAME" :desc "declare add: the author the form is signed with (default: $KIMUN_AUTHOR, else git config user.name, else kimun-<entry>)"}
   :entry {:ref "NAME" :desc "declare add: the entry writing (cli, mcp…); names the last-resort author kimun-NAME (default cli)"}
   :exact {:desc "declare about: only the term itself, not the more specific ones (UI.view.dashboard under UI.view)" :coerce :boolean}
   :proposition {:ref "ID" :desc "declare about: inspect a proposition by canonical ID and propositions referencing it"}
   :declared-only {:desc "declare read: do not run the readers of (reading …); only what the declarations say" :coerce :boolean}
   :check {:desc "declare generate: do not write; say which generated files differ from what their recipe gives today (exit 3 if any)" :coerce :boolean}})

(defn- answer
  "The `out/ok` envelope of `command` for operation body `b`, keeping the body's metadata."
  [command b]
  (vary-meta (out/ok command b) merge (meta b)))

(defn read-files
  "`declare read`: see `kimun.ops.declare/read-files`."
  [files opts ctx]
  (answer "declare read" (ops/read-files files opts ctx)))

(defn anchors-of
  "`declare anchors`: see `kimun.ops.declare/anchors`."
  [files opts ctx]
  (answer "declare anchors" (ops/anchors files opts ctx)))

(defn add-form
  "`declare add`: see `kimun.ops.declare/add-form!`."
  [argv opts ctx]
  (answer "declare add" (ops/add-form! argv opts ctx)))

(defn remove-form
  "`declare remove`: see `kimun.ops.declare/remove-form!`."
  [argv opts ctx]
  (answer "declare remove" (ops/remove-form! argv opts ctx)))

(defn terms-of
  "`declare terms`: see `kimun.ops.declare/terms`."
  [files opts ctx]
  (answer "declare terms" (ops/terms files opts ctx)))

(defn about-of
  "`declare about`: see `kimun.ops.declare/about`."
  [argv opts ctx]
  (answer "declare about" (ops/about argv opts ctx)))

(defn members-of
  "`declare members`: see `kimun.ops.declare/members`."
  [argv opts ctx]
  (answer "declare members" (ops/members argv opts ctx)))

(defn generate-of
  "`declare generate [--check]`: see `kimun.ops.declare/generate!`. With `--check`, any file
   that differs from what its recipe gives today is the failure `declare/generated-differs` (3)."
  [argv opts ctx]
  (let [{:keys [data check?]} (ops/generate! argv opts ctx)
        files (:files data)
        bad (remove #(= :same (:status %)) files)]
    (if (and check? (seq bad))
      (out/failure :declare/generated-differs
                   (str (count bad) " of " (count files)
                        " generated files differ from what their recipes give today: "
                        (str/join ", " (map #(str (:path %) " " (name (:status %))) bad)))
                   data 3)
      (out/ok (if check? "declare generate --check" "declare generate") {:data data}))))

(defn preview-of
  "`declare preview`: see `kimun.ops.declare/preview`."
  [argv opts ctx]
  (answer "declare preview" (ops/preview argv opts ctx)))

(def commands
  "Subcommand name → command fn `(fn [args opts ctx] envelope)`."
  {"read" read-files "anchors" anchors-of "add" add-form "remove" remove-form
   "terms" terms-of "about" about-of "members" members-of "generate" generate-of "preview" preview-of})

(defn dispatch
  "Runs subcommand `sub` of the `declare` group. `args` are the tokens after
   the subcommand; an unknown or missing subcommand is the failure `cli/usage`."
  [sub args opts ctx]
  (if-let [f (get commands sub)]
    (f (vec args) opts ctx)
    (args/usage! "declare" sub (str "unknown `declare` command: " (or sub "(none)") "; known: read, anchors, add, remove, terms, about, members, generate, preview") {})))
