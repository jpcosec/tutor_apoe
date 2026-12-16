(ns kimun.languages.doc
  "The `doc` of a file: what its text says by itself, before any declaration reads it.
   Markdown gives `:front` (YAML front matter), `:sections` and `:tables`; Clojure
   sources add `:code` (their outline), and the code languages their outline too.
   Pure parsing over `kimun.lib.markdown`, `kimun.clojure.interface` and `kimun.lib.code`;
   `kimun.lib.declare.reading` evaluates `(reading ...)` over it."
  (:require [clj-yaml.core :as yaml]
            [clojure.string :as str]
            [kimun.ports.interface.treesitter :as ts]
            [kimun.clojure.interface :as clojure-anchors]
            [kimun.code.interface.anchors :as code-anchors]
            [kimun.code.interface.cli :as code-cli]
            [kimun.markdown.interface.cst-ast :as cst-ast]
            [kimun.markdown.interface.tables :as tables]
            [kimun.markdown.interface.lines :as md-lines]))

(defn- markdown? [path] (boolean (re-find #"(?i)\.(md|markdown)$" (str path))))
(defn- clojure-source? [path] (boolean (re-find #"(?i)\.(clj|cljc)$" (str path))))

(defn- plain
  "The YAML value `v` as plain data: string keys, vectors, and scalars that are strings, numbers,
   booleans or nil (dates and any other object become strings)."
  [v]
  (cond
    (nil? v) nil
    (map? v) (into {} (map (fn [[k x]] [(if (string? k) k (str (plain k))) (plain x)])) v)
    (or (sequential? v) (set? v)) (mapv plain v)
    (or (string? v) (boolean? v)) v
    (number? v) v
    #?@(:clj [(instance? java.util.Date v)
              (let [i (.toInstant ^java.util.Date v)
                    s (str i)]
                (if (str/ends-with? s "T00:00:00Z") (subs s 0 10) s))])
    (keyword? v) (name v)
    :else (str v)))

(defn- front-of
  "The frontmatter map of the frontmatter block `lines` (fences included), or nil."
  [lines]
  (let [yaml-text (str/join "\n" (butlast (rest lines)))
        data (try (yaml/parse-string yaml-text :keywords false)
                  (catch #?(:clj Exception :cljs :default) _ nil))]
    (when (map? data) (plain data))))

(defn- heading
  "`[level title]` of a heading block, or nil."
  [b]
  (when (= :heading (:kind b))
    (when-let [[_ hashes more] (re-matches #"^ {0,3}(#{1,6})(?: (.*)|)$" (md-lines/strip-cr (first (:lines b))))]
      [(count hashes) (-> (or more "") (str/replace #"(?<!\\)\s+#+\s*$" "") (str/replace #"^#+$" "") str/trim)])))

(defn- strip-blank-edges [s] (str/replace s #"^(\s*\n)+|(\n\s*)+$" ""))

(defn- sections-of
  "The sections of the body blocks `blocks` (see the namespace docstring)."
  [blocks]
  (loop [bs blocks, stack [], cur nil, out []]
    (let [flush (fn [out] (if cur (conj out (update cur :text #(strip-blank-edges (str/join "\n" %)))) out))]
      (if-let [b (first bs)]
        (if-let [[level title] (heading b)]
          (let [stack' (conj (vec (take-while #(< (:level %) level) stack)) {:level level :title title})]
            (recur (rest bs) stack'
                   {:title title :level level :path (mapv :title stack') :text []}
                   (flush out)))
          (recur (rest bs) stack (when cur (update cur :text into (map md-lines/strip-cr (:lines b)))) out))
        (flush out)))))

(defn- tables-of
  "The `:tables` (see the namespace docstring) of the body `blocks` of a Markdown file."
  [blocks]
  (if-not (ts/available?)
    []
    (loop [bs blocks, stack [], out []]
      (if-let [b (first bs)]
        (if-let [[level title] (heading b)]
          (recur (rest bs) (conj (vec (take-while #(< (:level %) level) stack)) {:level level :title title}) out)
          (recur (rest bs) stack
                 (if-let [t (when (= :table (:kind b))
                              (tables/read-table (str/join "\n" (map md-lines/strip-cr (:lines b)))))]
                   (conj out {:path (mapv :title stack) :line (:start b) :header (:header t)
                              :rows (mapv :cells (:rows t))})
                   out)))
        out))))

(defn- code-outline
  "The `:code` of a code file of grammar `table`, or nil when the pod cannot parse it."
  [table text]
  (try (let [cst (code-anchors/parse table text)]
         (cond-> (code-anchors/code-outline table text cst)
           (= :python (:id table)) (assoc :commands (code-cli/commands text cst))))
       (catch #?(:clj Exception :cljs :default) _ nil)))

(defn doc-of
  "The `doc` (see the namespace docstring) of the file `path` whose content is
   `text`. Clojure sources (`.clj`/`.cljc`) also carry `:code` from
   `clojure-anchors/code-outline`, and the code languages of `code-anchors/table-for`
   from `code-anchors/code-outline` (Python with `:commands`), when the tree-sitter
   pod is available."
  [path text]
  (cond
    (markdown? path)
    (let [{:keys [blocks]} (cst-ast/segment (str/replace text "\r\n" "\n"))
          fm? (= :frontmatter (:kind (first blocks)))
          body (if fm? (rest blocks) blocks)]
      {:path path
       :front (when fm? (front-of (:lines (first blocks))))
       :sections (sections-of body)
       :tables (tables-of body)
       :text (str/join "\n" (map md-lines/strip-cr (mapcat :lines body)))})

    (clojure-source? path)
    {:path path
     :front nil
     :sections []
     :tables []
     :text text
     :code (when (ts/available?)
             (clojure-anchors/code-outline text))}

    (code-anchors/table-for path)
    {:path path
     :front nil
     :sections []
     :tables []
     :text text
     :code (when (ts/available?)
             (code-outline (code-anchors/table-for path) text))}

    :else
    {:path path :front nil :sections [] :tables [] :text text}))

;; --- running --------------------------------------------------------------------------------
