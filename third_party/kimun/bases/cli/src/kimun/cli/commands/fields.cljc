(ns kimun.cli.commands.fields
  "Projection-backed `kimun fields` commands (`get` / `set`, with v1 aliases
   `show`, `create`, `update`): reads and updates document fields declared via
   `(def-projection ...)` and `(isa (files ...) Class)` without a legacy store."
  (:require [babashka.fs :as fs]
            [kimun.ops.interface.models :as ops-models]
            [kimun.ops.interface.workspace :as ws]
            [clj-yaml.core :as yaml]
            [clojure.string :as str]
            [clojure.walk :as walk]
            [kimun.cli.args :as cli-args]
            [kimun.out.interface.out :as out]
            [kimun.base.interface.err :as err]
            [kimun.ops.interface.plugins :as plugins]))

(def usage
  "Usage lines of the `fields` group."
  ["kimun fields get DOC FIELD         read one field of linked Markdown document DOC"
   "kimun fields set DOC FIELD VALUE   validate and update one field via write-projection!"])

(defn- usage!
  "Raises `:cli/usage` for `fields` subcommand `sub`."
  [sub message]
  (cli-args/usage! "fields" sub (str "`fields " sub "` " message) {}))

(defn- plain
  "Converts YAML parsed collections recursively to plain Clojure maps/vectors with string keys."
  [v]
  (walk/postwalk
   #(cond
      (map? %) (into {} (map (fn [[k x]] [(if (keyword? k) (name k) (str k)) x])) %)
      (seq? %) (vec %)
      :else %)
   v))

(defn- parse-value
  "Parses VALUE token as YAML/JSON scalar or structure."
  [raw sub]
  (try
    (plain (yaml/parse-string raw :keywords false))
    (catch Exception e
      (usage! sub (str "cannot read VALUE `" raw "` as JSON or YAML: " (ex-message e))))))

(defn- doc-field-target
  "Extracts `[rel-path field-key]` from CLI `args` (supporting `DOC FIELD` or single-arg `docs/<path>/<field>`)."
  [args sub]
  (let [a (or (get args 0) (usage! sub "needs DOC and FIELD"))]
    (if (and (nil? (get args 1)) (str/starts-with? a "docs/"))
      (let [parts (vec (remove str/blank? (str/split (subs a 5) #"/")))
            field (peek parts)
            path (str/join "/" (pop parts))]
        (when (or (str/blank? path) (str/blank? field))
          (usage! sub (str "cannot parse target `" a "`")))
        [(ops-models/normalize-path path) field])
      (let [field (or (get args 1) (usage! sub "needs a FIELD name after DOC"))]
        [(ops-models/normalize-path a) (str field)]))))

(defn get-field
  "`fields get DOC FIELD`: reads field `FIELD` from document `DOC` using its
   matching `(def-projection ...)` in the live project session."
  [args _opts {:keys [cwd]}]
  (let [[rel field] (doc-field-target args "get")
        root (plugins/project-root (or cwd "."))]
    (plugins/with-project-session
     (str root)
     {:memory true :read-only true}
     (fn [{:keys [session]}]
       (let [db (ops-models/session-db session)
             proj (or (ops-models/linked-projection db root rel)
                      (err/raise :docs/missing (str "no projection linked to document `" rel "`") {:path rel}))
             abs (fs/path root rel)
             _ (when-not (fs/regular-file? abs)
                 (err/raise :docs/missing (str "document file not found: " rel) {:path rel}))
             raw (ops-models/raw-fields proj (slurp (str abs)))]
         (when-not (contains? raw field)
           (err/raise :fields/missing
                      (str "field `" field "` not present on `" rel "` under projection `" (:name proj) "`")
                      {:path rel :field field :projection (:name proj)}))
         (out/ok "fields get"
                 {:data {:doc rel
                         :projection (:name proj)
                         :model (:name proj)
                         :field field
                         :path field
                         :value (get raw field)}}))))))

(defn set-field
  "`fields set DOC FIELD VALUE`: updates field `FIELD` of `DOC` via SDK `(write-projection! ...)`."
  [args _opts {:keys [cwd]}]
  (let [[rel field] (doc-field-target args "set")
        raw-val (or (get args 2) (usage! "set" "needs a VALUE after DOC and FIELD"))
        val (parse-value raw-val "set")
        root (plugins/project-root (or cwd "."))]
    (plugins/with-project-session
     (str root)
     {:memory true}
     (fn [{:keys [session]}]
       (let [res (:value (ws/eval-in-session session (list 'write-projection! rel {field val})))]
         (out/ok "fields set"
                 {:data {:doc rel
                         :projection (:projection res)
                         :model (:projection res)
                         :field field
                         :path field
                         :value val
                         :written true
                         :content-hash (:content-hash res)}}))))))

(def spec
  "Options of the `fields` group."
  {})

(def commands
  "Subcommand name -> handler fn."
  {"get" get-field
   "show" get-field
   "set" set-field
   "create" set-field
   "update" set-field})

(defn dispatch
  "Runs subcommand `sub` of `fields` (`get` or `set`)."
  [sub args opts ctx]
  (if-let [f (get commands sub)]
    (f (vec args) opts ctx)
    (out/failure :cli/usage
                 (str (if sub (str "unknown subcommand `fields " sub "`") "missing subcommand for `fields`")
                      "; expected one of: " (str/join ", " (sort (keys commands))))
                 {:group "fields" :subcommand sub :known (vec (sort (keys commands)))}
                 6)))
