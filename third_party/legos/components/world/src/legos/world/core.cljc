(ns legos.world.core
  "La superficie de conocimiento que reemplaza a pron dentro de Legos,
   construida sobre Kimun como libreria Clojure (no subprocess, no HTTP).

   pron exponia un mundo (store SLDB+kgdb) como sesion con lexicon, eval de
   formas, proyeccion de documentos y lectura/escritura. Kimun ya sintetiza
   el grafo desde las fuentes y las declaraciones: este namespace es el
   adaptador fino que Legos necesita —abrir la sesion del proyecto una vez y
   mantenerla residente en el REPL, consultar el lexicon y el grafo, y
   evaluar formas de exploracion contra esa sesion.

   Kimun reemplaza a pron en casi todo; lo que este namespace agrega es el
   contrato de mundo de Legos (raiz del proyecto, fuentes declaradas) y nada
   de la maquinaria de store."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kimun.graph.interface.db :as kdb]
            [kimun.projection.interface.write :as kwrite]
            [kimun.session.interface.session :as session]
            [kimun.ops.interface.plugins :as plugins]))

(defn open-world
  "Opens a resident Kimun session over the project at `root` (the directory
   containing `kimun/`) with `kimun.ops.interface.plugins/open-project-session`:
   every `kimun/**/*.clj` declaration (project files and package entries) and
   the documents of every `def-projection` (Self docs, agent docs) evaluated
   once into the live graph, in memory. This is the REPL substrate: one
   session, many evaluations, no per-turn reload."
  ([root] (open-world root {}))
  ([root opts]
   (:session (plugins/open-project-session (str root) (merge {:memory true} opts)))))

(defn project-root
  "The absolute project root `world` was opened over."
  [world]
  (str (fs/real-path (fs/absolutize (:root world)))))

(defn- sdk-fn
  "The Kimun SDK function `sym` injected into `world` at `open-world`."
  [world sym]
  (or (get-in world [:extra-fns sym])
      (throw (ex-info (str "world has no Kimun SDK function " sym)
                      {:type :legos.world/no-sdk :fn sym}))))

(defn read-file
  "Reads the project file `rel-path` through Kimun (`read-file` of the SDK):
   `{:path :kind :content :line-count}`. The path is relative to the root
   and confined to it."
  [world rel-path]
  (let [r ((sdk-fn world 'read-file) rel-path)]
    (assoc r :content-hash (kwrite/content-hash (.getBytes ^String (:content r) "UTF-8")))))

(defn list-files
  "The repository files of the project (Kimun `list-files`), optionally
   filtered by a Kimun pattern."
  ([world] ((sdk-fn world 'list-files)))
  ([world pattern] ((sdk-fn world 'list-files) pattern)))

(defn write-file!
  "Writes `content` to the project file `rel-path` through Kimun's
   `guarded-save!` (`write-file!` of the SDK): confined to the root, merged
   3-way when `:expected-hash`+`:base` are given (else `:authoring/conflict`
   if the file changed), `kimun/**/*.clj` revalidated before writing, hooks
   run and the session reloaded. Returns the SDK result with `:document`
   (when Kimun can decompose the file; markdown needs its parser pod) and
   always `:content-hash`, the next `:expected-hash`."
  ([world rel-path content] (write-file! world rel-path content nil))
  ([world rel-path content opts]
   (let [res (try ((sdk-fn world 'write-file!) rel-path content opts)
                  (catch clojure.lang.ExceptionInfo e
                    ;; the file was already saved; only its structural view failed
                    (if (= :markdown/parser-unavailable (:type (ex-data e)))
                      {:written true :path rel-path :document nil}
                      (throw e))))]
     (assoc res :content-hash (kwrite/file-hash (let [p (fs/path rel-path)]
                                                  (if (fs/absolute? p) p (fs/path (project-root world) rel-path))))))))

(defn delete-file!
  "Deletes the file `path` (relative to the root, or absolute under a declared
   external root) through Kimun's activity funnel (`delete-file!` of the SDK).
   `opts` as in `write-file!`. The answer has the `:activity`, nil when the file
   did not exist."
  ([world path] (delete-file! world path nil))
  ([world path opts] ((sdk-fn world 'delete-file!) path opts)))

(defn revert!
  "Reverts activities through Kimun (`revert!` of the SDK, LIFO): `target` is an
   activity id, `[ids]` or `{:group g}`. A conflict raises `:write/conflict`
   with a unified diff per file in `:conflicts` and writes nothing; already
   reverted activities answer `{:status :already-reverted ...}`. The session
   follows the reverted paths. `opts`: `:actor`, `:reason`."
  ([world target] (revert! world target nil))
  ([world target opts] ((sdk-fn world 'revert!) target opts)))

(defn root-of
  "Project root of `env` (`:root`, or the root of its `:world`, or the current directory)."
  [env]
  (str (fs/real-path (fs/absolutize (or (:root env)
                                        (when (:world env) (project-root (:world env)))
                                        ".")))))

(defn resolve-path
  "Resolves `path` (relative to the root, absolute or `~`) against the root of
   `env` to `{:abs :rel :inside?}`; `:rel` is the root-relative path when inside."
  [env path]
  (let [root (root-of env)
        p (str path)
        p (cond (= "~" p) (System/getProperty "user.home")
                (str/starts-with? p "~/") (str (System/getProperty "user.home") (subs p 1))
                :else p)
        abs (str (fs/normalize (fs/absolutize (if (fs/absolute? p) (fs/path p) (fs/path root p)))))
        pref (str root "/")
        inside? (str/starts-with? abs pref)]
    {:abs abs :inside? inside? :rel (when inside? (subs abs (count pref)))}))

(defn reload!
  "Re-evaluates the project sources into the live session (after a file was
   created, restored or deleted outside the SDK writer)."
  [world]
  ((sdk-fn world 'reload!)))

(defn close-world
  "Closes the engine attached to `world` (see `kimun.session.interface.session/close!`)."
  [world]
  (session/close! world))

(defn db
  "The current immutable graph snapshot of `world`."
  [world]
  (:db (session/snapshot world)))

(defn lexicon
  "The world's vocabulary: relation names and type names declared in the
   graph. Equivalent to `PronKnowledge.lexicon`'s models+relations payload,
   for the declarations Kimun holds instead of SLDB models."
  [world]
  (let [d (db world)]
    {:relations (vec (sort (keys (:relations d))))
     :types (vec (sort (keys (:types d))))}))

(defn terms
  "Every term mentioned by the world's propositions and type bindings."
  [world]
  (kdb/terms (db world)))

(defn about-report
  "The raw Kimun about-report for `term`: `{:term :exact :levels :results}`
   where each result carries its `:proposition`, `:side` and `:other`."
  ([world term] (kdb/about (db world) (str term)))
  ([world term opts] (kdb/about (db world) (str term) opts)))

(defn about
  "Every proposition touching `term` in the live graph, flattened from the
   about-report: the exploration primitive —what the world says about a
   node, in both directions."
  ([world term] (about world term nil))
  ([world term opts]
   (mapv :proposition (:results (if opts
                                   (about-report world term opts)
                                   (about-report world term))))))

(defn transact
  "Applies kernel `ops` (e.g. `{:op :assert ...}`) to the live graph in one
   transaction, in memory only —nothing reaches disk until the sources
   themselves are written. Returns the new db. This is the write path the
   `knowledge.write` piece uses after loop authorization."
  [world ops]
  (session/transact! world ops))

(defn edit-file!
  "Edits the project file `rel-path` through Kimun's `edit-file!` (K3): `edits`
   is `[{:old :new :replace-all?}]`, applied atomically to the snapshot whose
   hash is `:expected-hash` (required in `opts`, the `:content-hash` of a
   read). Each `old` must be unique (or `:replace-all?`) and the spans must not
   overlap; Kimun tries exact first and then its fallback matchers, and says
   which one each edit used. Goes through the K1 funnel: the answer has the
   `:activity`, the `:matchers`, `:replacements` and the `:diff`. Always adds
   `:content-hash`, the next `:expected-hash`. `opts` as in `write-file!`."
  ([world rel-path edits opts]
   (let [res ((sdk-fn world 'edit-file!) rel-path edits opts)]
     (assoc res :content-hash (kwrite/file-hash (let [p (fs/path rel-path)]
                                                  (if (fs/absolute? p) p (fs/path (project-root world) rel-path))))))))

(defn assert!
  "Persists the proposition `prop` (`{:r :a :b}`) as a declaration in
   `kimun/<context>.clj` through Kimun's `assert!` (K5) and the K1 funnel: it
   survives `reload!`, git versions it and `revert!` removes it. `opts`:
   `:context` (where to declare), `:actor`/`:by`, `:reason`, `:group`. The
   answer has `:id`, `:proposition` and the `:activity`."
  ([world prop] (assert! world prop nil))
  ([world prop opts] ((sdk-fn world 'assert!) prop (or opts {}))))

(defn retract!
  "Removes the persisted proposition `prop-id` (Kimun `retract!`, K5); the removal
   is an activity too. `opts` as in `assert!`."
  ([world prop-id] (retract! world prop-id nil))
  ([world prop-id opts] ((sdk-fn world 'retract!) prop-id (or opts {}))))

(defn eval-form
  "Evaluates one Clojure form (or string of forms) in the world's resident
   sci session. Exploration queries (`about`, `terms`, `q`, ...) and, in the
   REPL, the agent's own moves run here. Returns `{:value v :db db}`."
  [world form]
  (session/eval! world form))
