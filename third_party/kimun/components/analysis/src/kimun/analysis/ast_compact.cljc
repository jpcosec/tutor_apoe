(ns kimun.analysis.ast-compact
  "Ring 2 AST compaction and structural inference (`docs/v2/drafts/arquitectura-anillos-plugins.md`):
   prunes raw body lines from ungoverned blocks while keeping line spans, byte
   counts, and canonical digests, collapses homogeneous sibling runs, and infers
   structural signatures for clustering heterogeneous corpora."
  (:require [clojure.string :as str]
            [kimun.ports.interface.hash :as hash]
            [kimun.ports.interface.treesitter :as ts]
            [kimun.base.interface.canon :as canon]
            [kimun.code.interface.anchors :as code]
            [kimun.markdown.interface.cst-ast :as cst-ast]
            [kimun.markdown.interface.lines :as md-lines]))

(def ^:private re-yaml-key
  #"^([A-Za-z0-9_\"'][A-Za-z0-9_.\"'-]*)[ \t]*:(?:[ \t].*|$)")

(def ^:private re-atx-heading
  #"^ {0,3}(#{1,6})(?: (.*)|)$")

(defn- format-of
  "Classifies `path` as `:markdown`, `:clojure`, the id of a code grammar of
   `kimun.lib.code.grammars` (`:python`, `:javascript`, `:typescript`, `:tsx`,
   `:sql`), or `:other`."
  [path]
  (let [p (str path)]
    (cond
      (re-find #"(?i)\.(md|markdown)$" p) :markdown
      (re-find #"(?i)\.(clj|cljc|cljs)$" p) :clojure
      (code/table-for p) (:id (code/table-for p))
      :else :other)))

(defn- utf8-bytes
  "Encodes string `s` as UTF-8 bytes."
  [s]
  #?(:clj (.getBytes ^String s java.nio.charset.StandardCharsets/UTF_8)
     :cljs (if (exists? js/TextEncoder)
             (.encode (js/TextEncoder.) s)
             (hash/utf8-bytes s))))

(defn- utf8-slice
  "Decodes UTF-8 byte slice `[start end)` from `bytes`."
  [bytes start end]
  #?(:clj (String. ^bytes bytes (int start) (int (- end start))
                   java.nio.charset.StandardCharsets/UTF_8)
     :cljs (let [view (.subarray bytes (int start) (int end))]
             (if (exists? js/TextDecoder)
               (.decode (js/TextDecoder. "utf-8") view)
               (.toString view "utf8")))))

(defn- byte-len
  "UTF-8 byte length of string `s`."
  [s]
  #?(:clj (alength (.getBytes ^String s java.nio.charset.StandardCharsets/UTF_8))
     :cljs (alength (utf8-bytes s))))

(defn- unquote-key
  "Strips matching surrounding single or double quotes from YAML key string `k`."
  [k]
  (if (and (>= (count k) 2)
           (or (and (str/starts-with? k "\"") (str/ends-with? k "\""))
               (and (str/starts-with? k "'") (str/ends-with? k "'"))))
    (subs k 1 (dec (count k)))
    k))

(defn- frontmatter-keys
  "Top-level YAML key names in order from a `:frontmatter` CST block's `:lines`."
  [lines]
  (let [inner (if (>= (count lines) 2) (subvec (vec lines) 1 (dec (count lines))) [])]
    (->> inner
         (map md-lines/strip-cr)
         (keep (fn [l]
                 (when-let [[_ raw-k] (re-matches re-yaml-key l)]
                   (unquote-key raw-k))))
         distinct
         vec)))

(defn- heading-info
  "Extracts `{:level n :title s}` from an ATX heading block."
  [lines]
  (when-let [[_ hashes more] (re-matches re-atx-heading (md-lines/strip-cr (first lines)))]
    {:level (count hashes)
     :title (-> (or more "")
                (str/replace #"(?<!\\)\s+#+\s*$" "")
                (str/replace #"^#+$" "")
                str/trim)}))

(defn- markdown-blocks
  "Summarizes non-blank Markdown CST blocks of `text` without retaining body lines."
  [host text]
  (let [{:keys [blocks]} (cst-ast/segment (str/replace (str text) "\r\n" "\n"))]
    (into []
          (keep (fn [{:keys [kind lines start] :as b}]
                  (when (not= :blank kind)
                    (let [txt (md-lines/block-text b)
                          base {:kind kind
                                :lines [start (+ start (count lines))]
                                :hash (canon/digest host txt)
                                :bytes (byte-len txt)}]
                      (cond
                        (= :heading kind) (merge base (heading-info lines))
                        (= :frontmatter kind) (assoc base :frontmatter-keys (frontmatter-keys lines))
                        :else base)))))
          blocks)))

(defn- unmeta
  "Unwraps Clojure `meta_lit`/`old_meta_lit` wrappers on a tree-sitter CST node."
  [node]
  (loop [n node]
    (let [vc (some #(when (= "value" (:field %)) %) (:children n))]
      (if (and n (#{"meta_lit" "old_meta_lit"} (:type n)) vc)
        (recur vc)
        n))))

(defn- clojure-form-kind
  "Classifies a top-level Clojure tree-sitter CST node."
  [node]
  (let [n (unmeta node)]
    (case (:type n)
      "comment" :comment
      "dis_expr" :discard
      "list_lit" (let [head (some #(when (= "value" (:field %)) %) (:children n))
                       h (unmeta head)
                       nm (when (= "sym_lit" (:type h))
                            (some #(when (= "sym_name" (:type %)) (:text %)) (:children h)))]
                   (case nm
                     "ns" :ns
                     ("defn" "defn-" "defmacro") :defn
                     ("def" "defonce" "defprotocol" "defrecord" "deftype" "defmulti") :def
                     :form))
      :form)))

(defn- span-lines
  "Half-open `[start end)` 0-based line range of tree-sitter CST node `node`."
  [node]
  (let [[sr _] (:start_point node)
        [er ec] (:end_point node)]
    [(long sr) (long (if (zero? ec) er (inc er)))]))

(defn- line-blocks
  "Fallback block segmentation splitting non-blank line runs of `text`."
  [host text]
  (let [lines (str/split (str/replace (str text) "\r\n" "\n") #"\n" -1)
        n (count lines)]
    (loop [i 0 cur-start nil cur-lines [] out []]
      (if (>= i n)
        (if (seq cur-lines)
          (let [txt (str/join "\n" cur-lines)]
            (conj out {:kind :block
                       :lines [cur-start (+ cur-start (count cur-lines))]
                       :hash (canon/digest host txt)
                       :bytes (byte-len txt)}))
          out)
        (let [l (nth lines i)]
          (if (str/blank? l)
            (if (seq cur-lines)
              (let [txt (str/join "\n" cur-lines)]
                (recur (inc i) nil []
                       (conj out {:kind :block
                                  :lines [cur-start (+ cur-start (count cur-lines))]
                                  :hash (canon/digest host txt)
                                  :bytes (byte-len txt)})))
              (recur (inc i) nil [] out))
            (recur (inc i) (or cur-start i) (conj cur-lines l) out)))))))

(defn- clojure-blocks
  "Summarizes top-level Clojure forms via tree-sitter when available, falling back
   to `line-blocks`."
  [host text]
  (if-not (ts/available?)
    (line-blocks host text)
    (let [bytes (utf8-bytes text)
          root (first (ts/parse-lang text "clojure"))]
      (into []
            (keep (fn [node]
                    (when (:named node)
                      (let [s (:start_byte node)
                            e (:end_byte node)
                            slice (utf8-slice bytes s e)]
                        {:kind (clojure-form-kind node)
                         :lines (span-lines node)
                         :hash (canon/digest host slice)
                         :bytes (- e s)}))))
            (:children root)))))

(defn- code-blocks
  "Summarizes the top-level nodes of a code file of grammar `table` through the
   generic tree-sitter adapter, falling back to `line-blocks`."
  [host table text]
  (or (when (ts/available?)
        (try (code/top-level-blocks host table text)
             (catch #?(:clj Exception :cljs :default) _ nil)))
      (line-blocks host text)))

(defn- segment-blocks
  "Segments `text` according to `path` format without preserving raw block bodies."
  [host path text]
  (case (format-of path)
    :markdown (markdown-blocks host text)
    :clojure (clojure-blocks host text)
    (if-let [table (code/table-for path)]
      (code-blocks host table text)
      (line-blocks host text))))

(defn- collapsible?
  "True when block `b` may participate in a compacted homogeneous sibling run."
  [preserve-headings? b]
  (let [k (:kind b)]
    (and (not= :frontmatter k)
         (or (not preserve-headings?) (not= :heading k)))))

(defn- flush-run
  "Emits either raw blocks or a single `:compacted-run` node when `(count run) >= min-run`."
  [min-run preserve-headings? run]
  (if (and (seq run)
           (>= (count run) min-run)
           (collapsible? preserve-headings? (first run)))
    [{:kind :compacted-run
      :block-kind (:kind (first run))
      :count (count run)
      :lines [(first (:lines (first run))) (second (:lines (last run)))]
      :hashes (mapv :hash run)}]
    run))

(defn compact-ast
  "Prunes raw body lines from `text` (at `path`) and collapses consecutive
   sibling runs of `>= min-run` homogeneous non-heading/non-frontmatter blocks.
   Options: `:min-run` (default 3) and `:preserve-headings?` (default true).
   Returns `{:path :original-blocks :compacted-nodes :ratio :nodes}`."
  ([host path text] (compact-ast host path text {}))
  ([host path text {:keys [min-run preserve-headings?]
                    :or {min-run 3 preserve-headings? true}}]
   (let [threshold (max 1 (long (or min-run 3)))
         blocks (segment-blocks host path text)
         runs (partition-by (fn [b]
                              (if (collapsible? preserve-headings? b)
                                [:collapsible (:kind b)]
                                [:keep (System/identityHashCode b)]))
                            blocks)
         nodes (into [] (mapcat #(flush-run threshold preserve-headings? %)) runs)
         n1 (count blocks)
         n2 (count nodes)
         ratio (if (pos? n1) (double (/ n2 n1)) 1.0)]
     {:path path
      :original-blocks n1
      :compacted-nodes n2
      :ratio ratio
      :nodes nodes})))

(defn infer-structure
  "Infers a structural profile for `text` at `path`:
   `{:path :format :frontmatter-keys :heading-skeleton :block-counts :signature-hash}`."
  [host path text]
  (let [fmt (format-of path)
        blocks (segment-blocks host path text)
        fm-keys (vec (or (:frontmatter-keys (first (filter #(= :frontmatter (:kind %)) blocks))) []))
        skeleton (into []
                       (keep (fn [b]
                               (when (= :heading (:kind b))
                                 {:level (:level b) :title (:title b)})))
                       blocks)
        counts (frequencies (map :kind blocks))
        sig (canon/digest host {:format fmt
                                :frontmatter-keys fm-keys
                                :heading-skeleton skeleton})]
    {:path path
     :format fmt
     :frontmatter-keys fm-keys
     :heading-skeleton skeleton
     :block-counts counts
     :signature-hash sig}))

(defn cluster-structures
  "Groups `items` (either a `{path text}` map or a seq of `{:path :text}` maps)
   by inferred `:signature-hash`, returning clusters sorted by `:count`
   descending and then `:signature-hash` ascending."
  [host items]
  (let [entries (if (map? items)
                  (for [[p t] items] {:path p :text t})
                  items)
        inferred (map #(infer-structure host (:path %) (:text %)) entries)
        grouped (group-by :signature-hash inferred)]
    (->> (for [[sig group] grouped
               :let [first-doc (first group)]]
           {:signature-hash sig
            :format (:format first-doc)
            :frontmatter-keys (:frontmatter-keys first-doc)
            :heading-skeleton (:heading-skeleton first-doc)
            :count (count group)
            :paths (vec (sort (map :path group)))})
         (sort-by (juxt (comp - :count) :signature-hash))
         vec)))
