(ns legos.world.interface
  "Public interface of the `world` component."
  (:require [legos.world.core :as core]))

(defn about
  "Every proposition touching `term` in the live graph, in both directions: the exploration primitive that answers what the world says about a node."
  ([world term] (core/about world term))
  ([world term opts] (core/about world term opts)))

(defn close-world
  "Closes the engine attached to `world` (see `kimun.session.interface.session/close!`)."
  [world]
  (core/close-world world))

(defn db
  "The current immutable graph snapshot of `world`."
  [world]
  (core/db world))

(defn eval-form
  "Evaluates one Clojure form (or string of forms) in the world's resident sci session."
  [world form]
  (core/eval-form world form))

(defn lexicon
  "The world's vocabulary: relation names and type names declared in the graph."
  [world]
  (core/lexicon world))

(defn open-world
  "Opens a resident Kimun session over the project at `root` (the directory containing `kimun/`), evaluating every `kimun/**/*.clj` declaration once into the live graph."
  ([root] (core/open-world root))
  ([root opts] (core/open-world root opts)))

(defn transact
  "Applies kernel `ops` (e.g."
  [world ops]
  (core/transact world ops))

(defn project-root
  "The absolute project root `world` was opened over."
  [world]
  (core/project-root world))

(defn read-file
  "Reads the project file `rel-path` through Kimun: `{:path :kind :content :line-count}`."
  [world rel-path]
  (core/read-file world rel-path))

(defn list-files
  "The repository files of the project (Kimun `list-files`), optionally filtered by a Kimun pattern."
  ([world] (core/list-files world))
  ([world pattern] (core/list-files world pattern)))

(defn write-file!
  "Writes `content` to the project file `rel-path` through Kimun's guarded save (confined, 3-way merge on `:expected-hash`, `kimun/**` revalidated, session reloaded)."
  ([world rel-path content] (core/write-file! world rel-path content))
  ([world rel-path content opts] (core/write-file! world rel-path content opts)))

(defn reload!
  "Re-evaluates the project sources into the live session."
  [world]
  (core/reload! world))

(defn delete-file!
  "Deletes the file `path` through Kimun's activity funnel; opts `:group :actor :reason :external-roots`."
  ([world path] (core/delete-file! world path))
  ([world path opts] (core/delete-file! world path opts)))

(defn revert!
  "Reverts Kimun activities (id, [ids] or {:group g}), LIFO; a conflict raises `:write/conflict` with the diff and writes nothing."
  ([world target] (core/revert! world target))
  ([world target opts] (core/revert! world target opts)))

(defn root-of
  "Project root of `env` (`:root` or the root of its `:world`)."
  [env]
  (core/root-of env))

(defn resolve-path
  "Resolves `path` (relative, absolute or `~`) against the root of `env` to `{:abs :rel :inside?}`."
  [env path]
  (core/resolve-path env path))

(defn edit-file!
  "Edits `rel-path` through Kimun's `edit-file!` (K3): `[{:old :new :replace-all?}]`, atomic, with `:expected-hash` in `opts`; the answer has `:activity`, `:matchers`, `:replacements`, `:diff`."
  [world rel-path edits opts]
  (core/edit-file! world rel-path edits opts))

(defn assert!
  "Persists the proposition `prop` `{:r :a :b}` as a declaration in `kimun/<context>.clj` through Kimun's `assert!` (K5); survives `reload!` and `revert!` removes it."
  ([world prop] (core/assert! world prop))
  ([world prop opts] (core/assert! world prop opts)))

(defn retract!
  "Removes the persisted proposition `prop-id` through Kimun's `retract!` (K5)."
  ([world prop-id] (core/retract! world prop-id))
  ([world prop-id opts] (core/retract! world prop-id opts)))
