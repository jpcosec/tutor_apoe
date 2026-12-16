(ns kimun.code-mode.code-mode
  "Read-only Code Mode surface: exposes the `sdk` catalog and evaluates Clojure
   expressions inside an isolated `sci` context pinned to `kimun.code` with no
   Java interop, no file/process/eval primitives, only the 11 read-only `sdk/*`
   functions, JSON/EDN-safe output normalization, and a 65536-byte UTF-8 JSON
   output cap."
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [sci.core :as sci]))

(def max-output-bytes
  "Maximum UTF-8 byte length of the JSON-serialized evaluation result (64 KiB)."
  65536)

(def default-timeout-ms
  "Default hard subprocess timeout in milliseconds for Code Mode evaluation."
  5000)

(def catalog
  "Metadata catalog of the read-only `sdk` namespace exposed inside Code Mode."
  {:namespace "sdk"
   :eval-namespace "kimun.code"
   :read-only true
   :limits {:max-output-bytes max-output-bytes
            :default-timeout-ms default-timeout-ms}
   :functions
   [{:name "sdk/catalog"
     :signature "(sdk/catalog)"
     :doc "Return this read-only SDK catalog with signatures, docs, limits, and examples."
     :example "(map :name (:functions (sdk/catalog)))"}
    {:name "sdk/read"
     :signature "(sdk/read) | (sdk/read {:files [path ...] :declared-only bool})"
     :doc "Evaluate declaration files (default: *.clj under kimun/) as one project and return propositions plus reader outputs."
     :example "(get-in (sdk/read {:declared-only true}) [:summary])"}
    {:name "sdk/anchors"
     :signature "(sdk/anchors) | (sdk/anchors {:files [path ...] :since commit})"
     :doc "Resolve (at ...) anchors against project files; with :since (or store pointer) compare against git."
     :example "(->> (:anchors (sdk/anchors)) (filter #(= :mutated (:status %))) (group-by #(get-in % [:anchor :path])))"}
    {:name "sdk/terms"
     :signature "(sdk/terms) | (sdk/terms {:files [path ...]})"
     :doc "List every term across declarations with proposition counts and dotted ancestors (including implicit ones)."
     :example "(filter :implicit (:terms (sdk/terms)))"}
    {:name "sdk/about"
     :signature "(sdk/about term) | (sdk/about term {:exact bool :files [path ...]})"
     :doc "Query propositions naming term (or its dotted descendants unless :exact is true) and one-level proposition references."
     :example "(:results (sdk/about \"UI.view\" {:exact true}))"}
    {:name "sdk/about-path"
     :signature "(sdk/about-path path) | (sdk/about-path path {:files [path ...]})"
     :doc "Query what is known about a project file path via anchors, (files ...) patterns, (generated ...) nodes, and reader sources."
     :example "(:results (sdk/about-path \"src/app.clj\"))"}
    {:name "sdk/members"
     :signature "(sdk/members pattern)"
     :doc "Expand a (files PATTERN) glob against current project files (from git or directory walk)."
     :example "(:members (sdk/members \"src/**/*.cljc\"))"}
    {:name "sdk/changed"
     :signature "(sdk/changed) | (sdk/changed {:since commit})"
     :doc "Report files changed in git since the store pointer (or :since) and mark states for tracked documents."
     :example "(:changed (sdk/changed {:since \"HEAD~1\"}))"}
    {:name "sdk/seen"
     :signature "(sdk/seen)"
     :doc "Read the store's seen.edn git pointer commit and whether it is behind HEAD."
     :example "(sdk/seen)"}
    {:name "sdk/health"
     :signature "(sdk/health) | (sdk/health {:full bool})"
     :doc "Return the store health verdict (:ok, :degraded, or :needs-human), summary, findings, and scope."
     :example "(:status (sdk/health))"}
    {:name "sdk/grep"
     :signature "(sdk/grep pattern) | (sdk/grep pattern {:literal bool :ignore-case bool :glob glob-or-globs :context n :limit n})"
     :doc "Search project file contents (pure Clojure; regex unless :literal; :glob one or more include globs; git-ignored and binary files skipped). Answers {:matches [{:path :line :column :text :before :after}] :files-searched n :truncated bool}."
     :example "(sdk/grep \"declare\" {:glob \"kimun/**/*.clj\" :limit 10})"}]})

(def ^:private denied-symbols
  "Symbols explicitly denied inside the Code Mode SCI context."
  '[eval load-string load-file load-reader load read read-line read-string
    slurp spit alter-var-root intern ns-resolve resolve requiring-resolve
    require use import in-ns ns find-ns all-ns create-ns remove-ns alias refer
    agent send send-off future pmap pcalls pvalues shutdown-agents
    tap> add-tap remove-tap file-seq line-seq])

(def ^:private eval-ns-name
  "Fixed evaluation namespace inside SCI."
  'kimun.code)

(defn- unconfigured-fn
  "Placeholder function when an injected `sdk-fns` entry is missing."
  [k]
  (fn [& _]
    (err/raise :code-mode/eval
               (str "sdk/" (name k) " is not available in this evaluation context")
               {:sdk-fn (str "sdk/" (name k))})))

(defn- sdk-namespace
  "Builds the read-only `sdk` namespace map backed by `sdk-fns`."
  [sdk-fns]
  (let [get-fn (fn [k] (or (get sdk-fns k) (unconfigured-fn k)))
        catalog-fn (or (:catalog sdk-fns) (constantly catalog))
        read-fn (get-fn :read)
        anchors-fn (get-fn :anchors)
        terms-fn (get-fn :terms)
        about-fn (get-fn :about)
        about-path-fn (get-fn :about-path)
        members-fn (get-fn :members)
        changed-fn (get-fn :changed)
        seen-fn (get-fn :seen)
        health-fn (get-fn :health)
        grep-fn (get-fn :grep)]
    {'catalog (fn ([] (catalog-fn)))
     'read (fn ([] (read-fn)) ([opts] (read-fn opts)))
     'anchors (fn ([] (anchors-fn)) ([opts] (anchors-fn opts)))
     'terms (fn ([] (terms-fn)) ([opts] (terms-fn opts)))
     'about (fn ([term] (about-fn term)) ([term opts] (about-fn term opts)))
     'about-path (fn ([path] (about-path-fn path)) ([path opts] (about-path-fn path opts)))
     'members (fn ([pattern] (members-fn pattern)))
     'changed (fn ([] (changed-fn)) ([opts] (changed-fn opts)))
     'seen (fn ([] (seen-fn)))
     'health (fn ([] (health-fn)) ([opts] (health-fn opts)))
     'grep (fn ([pattern] (grep-fn pattern {})) ([pattern opts] (grep-fn pattern opts)))}))

(defn- make-ctx
  "Fresh isolated SCI context with no Java interop and only `sdk` exposed."
  [sdk-fns]
  (sci/init {:classes {:allow []}
             :deny denied-symbols
             :namespaces {'sdk (sdk-namespace sdk-fns)}}))

(defn- sanitize
  "Normalizes `v` to JSON/EDN-safe Clojure data; enforces finite element bounds
   and raises `:code-mode/eval` on non-serializable values."
  [v max-bytes]
  (cond
    (nil? v) nil
    (or (boolean? v) (string? v) (keyword? v) (symbol? v)) v
    (char? v) (str v)
    (number? v) (do (when (and (or (double? v) (float? v))
                               (or (Double/isNaN (double v)) (Double/isInfinite (double v))))
                      (err/raise :code-mode/eval
                                 "evaluation result contains non-finite number (NaN or Infinity)"
                                 {}))
                    (if (ratio? v) (double v) v))
    (var? v) (str v)
    (map? v) (do (when (seq (drop max-bytes v))
                   (err/raise :code-mode/output-too-large
                              (str "code evaluation output exceeds " max-bytes " UTF-8 bytes")
                              {:max-bytes max-bytes}))
                 (into {}
                       (map (fn [[k val]]
                              [(sanitize k max-bytes) (sanitize val max-bytes)]))
                       v))
    (or (vector? v) (set? v) (sequential? v))
    (do (when (seq (drop max-bytes v))
          (err/raise :code-mode/output-too-large
                     (str "code evaluation output exceeds " max-bytes " UTF-8 bytes")
                     {:max-bytes max-bytes}))
        (mapv #(sanitize % max-bytes) v))
    :else
    (err/raise :code-mode/eval
               (str "evaluation result is not JSON/EDN-serializable data: " (pr-str v))
               {:value-type (str (type v))})))

(defn- find-code-mode-error
  "Walks the cause chain of `e` to find the first `:code-mode/*` exception data."
  [e]
  (loop [x e]
    (cond
      (nil? x) nil
      (some-> (ex-data x) :type namespace (= "code-mode")) x
      :else (recur (ex-cause x)))))

(defn- parse-error?
  "True when `e` came from SCI/edamame parsing."
  [e]
  (let [d (ex-data e)
        t (:type d)]
    (or (= "parse" (:phase d))
        (= :sci.error/parse t)
        (and (keyword? t) (= "edamame" (namespace t))))))

(defn- rethrow-eval-error
  "Converts SCI or SDK exceptions into typed `:code-mode/*` errors."
  [e]
  (if-let [cm (find-code-mode-error e)]
    (throw cm)
    (let [d (ex-data e)
          loc (select-keys d [:line :column])]
      (if (parse-error? e)
        (err/raise :code-mode/syntax (str "syntax error: " (ex-message e)) loc)
        (err/raise :code-mode/eval (or (ex-message e) (str (class e))) loc)))))

(defn eval-code
  "Evaluates `code` (string) in an isolated SCI context pinned to `kimun.code`,
   with read-only `sdk/*` backed by `sdk-fns`. Normalizes the result into
   JSON/EDN-safe data and enforces the UTF-8 JSON size limit (`max-output-bytes`,
   default 65536). Returns `{:result val :bytes n :ns \"kimun.code\"}`; raises
   `:code-mode/syntax`, `:code-mode/eval`, or `:code-mode/output-too-large`."
  [{:keys [code sdk-fns max-bytes] :or {sdk-fns {} max-bytes max-output-bytes}}]
  (when-not (string? code)
    (err/raise :code-mode/syntax "code must be a string" {:got (str (type code))}))
  (let [ctx (make-ctx sdk-fns)
        eval-ns (sci/create-ns eval-ns-name nil)
        val (try
              (binding [*out* (java.io.Writer/nullWriter)
                        *in* (java.io.BufferedReader. (java.io.StringReader. ""))]
                (:val (sci/eval-string+ ctx code {:ns eval-ns})))
              (catch Throwable e
                (rethrow-eval-error e)))
        safe (sanitize val max-bytes)
        encoded (try
                  (json/generate-string safe)
                  (catch Throwable e
                    (err/raise :code-mode/eval
                               (str "cannot JSON-encode result: " (ex-message e))
                               {})))
        n (alength (.getBytes encoded "UTF-8"))]
    (when (> n max-bytes)
      (err/raise :code-mode/output-too-large
                 (str "code evaluation output exceeds " max-bytes " UTF-8 bytes (got " n " bytes); filter or aggregate before returning")
                 {:bytes n :max-bytes max-bytes}))
    {:result safe :bytes n :ns (str eval-ns-name)}))
