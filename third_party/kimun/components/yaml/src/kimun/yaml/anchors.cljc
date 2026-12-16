(ns kimun.yaml.anchors
  "Structural anchors of YAML (`.yaml`, `.yml`, and the YAML of a Markdown
   frontmatter read through `{:in :yaml}`) as EVIDENCE, with no identity: a value
   selected by its path of mapping keys, its exact text and its half-open line
   range. Pure over the CST the tree-sitter pod gives (`parse-lang` with grammar
   `yaml`, `tree-sitter-yaml`); nothing here parses YAML by hand.

   A PART is every entry of a mapping (a `key: value` pair, block or flow) and
   every item of a sequence (`- x`, or an element of `[a, b]`), at any depth. Its
   locator is `{:key [K …]}`: the path from the top of the document, each K a
   string (a mapping key, quotes removed) or a whole number (the 0-based index of
   a sequence item, as JSON Pointer, RFC 6901, counts them). Its text, hash and
   lines are those of the whole entry (`status: draft`, key included; `- x`, dash
   included); the hash is `kimun.kernel.base.canon/digest` of that text. A path
   that occurs twice (a repeated key, or the same path in two documents of the
   stream) is ambiguous and nothing is chosen."
  (:require [clojure.string :as str]
            [kimun.base.interface.canon :as canon]
            [kimun.ports.interface.treesitter :as ts]
            [kimun.trees.interface.language :as language]
            [kimun.code.interface.anchors :as code]))

(defn- utf8-bytes
  "The UTF-8 bytes of `text` (CLJS: `TextEncoder`)."
  [text]
  #?(:clj (.getBytes ^String text java.nio.charset.StandardCharsets/UTF_8)
     :cljs (.encode (js/TextEncoder.) text)))

(defn- scalar-key
  "The key text of the CST node `n` (a `flow_node` in field `key`): its scalar
   without the quotes of a quoted scalar."
  [bytes n]
  (let [t (str/trim (code/node-text bytes n))]
    (if (and (>= (count t) 2) (contains? #{\" \'} (first t)) (= (first t) (last t)))
      (subs t 1 (dec (count t)))
      t)))

(defn- collection
  "The mapping or sequence node `n` holds (through `block_node`/`flow_node`
   wrappers), or nil for a scalar."
  [n]
  (loop [n n]
    (case (:type n)
      ("block_node" "flow_node" "document") (recur (first (code/named-children n)))
      ("block_mapping" "flow_mapping" "block_sequence" "flow_sequence") n
      nil)))

(defn- entries
  "`[[step entry-node value-node] …]` of the collection node `c`: a mapping's
   pairs by key, a sequence's items by index."
  [bytes c]
  (case (:type c)
    ("block_mapping" "flow_mapping")
    (for [p (code/named-children c)
          :when (contains? #{"block_mapping_pair" "flow_pair"} (:type p))
          :let [k (code/field-child p "key")]
          :when k]
      [(scalar-key bytes k) p (code/field-child p "value")])

    "block_sequence"
    (map-indexed (fn [i item] [i item (first (code/named-children item))])
                 (filter #(= "block_sequence_item" (:type %)) (code/named-children c)))

    "flow_sequence"
    (map-indexed (fn [i item] [i item item])
                 (filter #(contains? #{"flow_node" "flow_pair"} (:type %)) (code/named-children c)))
    []))

(defn- walk
  "The parts under the collection `c` at path `path`, in source order."
  [host bytes c path]
  (mapcat (fn [[step node value]]
            (let [p (conj path step)
                  t (code/node-text bytes node)]
              (cons {:locator {:key p} :kind :key :lines (code/span-lines node)
                     :text t :hash (canon/digest host t)}
                    (when-let [inner (some-> value collection)]
                      (walk host bytes inner p)))))
          (entries bytes c)))

(defn parts
  "The parts of the YAML `text` (see the namespace docstring), in source order:
   `[{:locator {:key [K …]} :kind :key :lines :text :hash}]`. `cst` defaults to
   the pod's `parse-lang` of `text` with grammar `yaml`."
  ([host text] (parts host text (ts/parse-lang text "yaml")))
  ([host text cst]
   (let [root (if (vector? cst) (first cst) cst)
         bytes (utf8-bytes text)]
     (vec (mapcat (fn [doc] (when-let [c (collection doc)] (walk host bytes c [])))
                  (filter #(= "document" (:type %)) (code/named-children root)))))))

(defn- key-path?
  "True when `v` is a non-empty vector of strings and whole numbers >= 0."
  [v]
  (and (vector? v) (seq v) (every? #(or (string? %) (nat-int? %)) v)))

(defn read-locator
  "The inner `locator` of `(at path & locator)` declared at `at` as `{:kind :key
   :locator {:key [K …]}}` when it is a YAML key path; nil when its first element is
   a vector (not a YAML form); raises `declare/bad-locator` for any other form."
  [at path locator]
  (let [[v] locator
        malformed (fn [why] (language/malformed at path locator why))]
    (cond
      (vector? v) nil
      (and (map? v) (= #{:key} (set (keys v))))
      (do (when-not (= 1 (count locator)) (malformed "a YAML key path is the whole locator"))
          (when-not (key-path? (:key v))
            (malformed "the YAML locator is {:key [K …]}, each K a key string or a 0-based sequence index"))
          {:kind :key :locator v})
      :else (malformed "a YAML file anchors whole or by {:key [K …]}"))))

(defn- find-parts
  "The parts of `ps` whose locator is `locator`, in source order."
  [ps locator]
  (filterv #(= locator (:locator %)) ps))

(defn- yaml-path? [path] (boolean (re-find #"(?i)\.(yaml|yml)$" (str path))))

(def language
  "YAML (`.yaml`, `.yml`) as a `kimun.kernel.trees.language` map: the entries of
   `parts` selected by `{:key [K …]}`, none when the pod is not there or cannot
   read the text; a repeated path is ambiguous. It is also the language of
   `{:in :yaml}` (the YAML of a Markdown frontmatter)."
  {:id :yaml
   :accepts? yaml-path?
   :locator read-locator
   :parts (fn [host text]
            (when (ts/available?)
              (try (parts host text)
                   (catch #?(:clj Exception :cljs :default) _ nil))))
   :find find-parts
   :unsupported "a YAML file anchors whole or by {:key [K …]}"})
