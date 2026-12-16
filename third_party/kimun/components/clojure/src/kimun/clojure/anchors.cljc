(ns kimun.clojure.anchors
  "Structural anchors of Clojure source (`.clj` and `.cljc`) as EVIDENCE, with
   no identity: a definition selected by name, its exact text and its half-open
   line range. The namespace is pure over the CST: it reads no file and writes
   nothing; `definitions` asks the tree-sitter pod for the CST (the same
   `parse-lang` used by the Markdown and Python adapters) and then only walks
   the nodes of the grammar.

   A DEFINITION is a direct top-level list whose operator is `defn`, `defn-` or
   `defmacro`; its name is the symbol after the operator, metadata included
   (`(defn ^:private foo …)` is `foo`). Forms that are discarded (`#_`), quoted
   (`'…`) or inside a reader conditional (`#?`, `#?@`) are not definitions, and
   neither is a `defn` nested inside another form: only the children of the
   root are considered. A metadata wrapper around the whole list (`^:x (defn …)`)
   is still a direct form and is kept as the definition's exact text.

   The hash is `kimun.kernel.base.canon/digest` of the exact source text of the
   definition (the whole direct form, metadata wrapper included); the lines are
   `[start end)` counted from 0 exactly as `kimun.lib.markdown.anchors`
   does. A name may occur more than once: `resolve` returns every definition
   and never chooses one.

   The selector is exactly `{:defn \"name\"}` with a non-blank string and no
   other key; `selector` returns that name or nil."
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [kimun.ports.interface.hash :as hash]
            [kimun.ports.interface.treesitter :as ts]
            [kimun.base.interface.canon :as canon]
            [kimun.trees.interface.language :as language]))

(def ^:private defn-forms #{"defn" "defn-" "defmacro"})
(def ^:private def-forms #{"def" "defonce" "defprotocol" "defrecord" "deftype" "defmulti"})
(def ^:private docstring-forms #{"defn" "defn-" "defmacro" "defprotocol"})
(def ^:private metadata-types #{"meta_lit" "old_meta_lit"})
(def ^:private element-selector-keys #{:defn :def :ns :docstring :ns-docstring})

(defn element-selector
  "Parses a single-key Clojure element selector (`{:defn s}`, `{:def s}`,
   `{:ns s}`, `{:docstring s}`, or `{:ns-docstring s}` with a non-blank string
   `s`), returning `{:key k :name s}` or nil."
  [locator]
  (when (and (map? locator) (= 1 (count locator)))
    (let [[k v] (first locator)]
      (when (and (contains? element-selector-keys k)
                 (string? v)
                 (not (str/blank? v)))
        {:key k :name v}))))

(defn selector
  "The definition name of `locator` when it is exactly `{:defn \"name\"}` with
   a non-blank string, else nil."
  [locator]
  (when-let [{:keys [key name]} (element-selector locator)]
    (when (= :defn key) name)))

(defn- value-child
  "The child in field `value`, or nil."
  [node]
  (some (fn [c] (when (= "value" (:field c)) c)) (:children node)))

(defn- unmeta
  "`node` with any metadata wrappers around it removed (outermost first)."
  [node]
  (loop [n node]
    (if (and n (contains? metadata-types (:type n)) (value-child n))
      (recur (value-child n))
      n)))

(defn- simple-symbol-name
  "The text of the `sym_name` of a simple symbol node (no namespace), or nil."
  [node]
  (let [n (unmeta node)]
    (when (and (= "sym_lit" (:type n))
               (not (some #(= "sym_ns" (:type %)) (:children n))))
      (some (fn [c] (when (= "sym_name" (:type c)) (:text c))) (:children n)))))

(defn- value-nodes
  "The children of a list in field `value`, in source order."
  [node]
  (filterv #(= "value" (:field %)) (:children node)))

(defn- root-children
  "The direct children of the CST root, accepting either `[root]` or `root`."
  [cst]
  (let [root (if (and (vector? cst) (= 1 (count cst))) (first cst) cst)]
    (if (= "source" (:type root)) (:children root) [])))

(defn- span-lines
  "The half-open `[start end)` line range of `node`, 0-based."
  [node]
  (let [[sr _] (:start_point node)
        [er ec] (:end_point node)]
    [sr (if (zero? ec) er (inc er))]))

(defn- utf8-bytes
  "The UTF-8 bytes of `text`. CLJS uses `TextEncoder` when the host has it and
   otherwise the existing Node helper; it never falls back to character indexes."
  [text]
  #?(:clj (.getBytes ^String text java.nio.charset.StandardCharsets/UTF_8)
     :cljs (if (exists? js/TextEncoder)
             (.encode (js/TextEncoder.) text)
             (hash/utf8-bytes text))))

(defn- utf8-slice
  "The substring of `bytes` covering UTF-8 bytes `[start end)`."
  [bytes start end]
  #?(:clj (String. ^bytes bytes (int start) (int (- end start))
                   java.nio.charset.StandardCharsets/UTF_8)
     :cljs (let [view (.subarray bytes (int start) (int end))]
             (if (exists? js/TextDecoder)
               (.decode (js/TextDecoder. "utf-8") view)
               (.toString view "utf8")))))

(defn- kwd-name
  "Keyword name string (without leading `:`) of a `kwd_lit` node, or nil."
  [node]
  (let [n (unmeta node)]
    (when (= "kwd_lit" (:type n))
      (let [ns-part (some #(when (= "kwd_ns" (:type %)) (:text %)) (:children n))
            nm-part (some #(when (= "kwd_name" (:type %)) (:text %)) (:children n))]
        (if ns-part (str ns-part "/" nm-part) nm-part)))))

(defn- str-lit-node
  "Unwrapped `str_lit` node when `node` (after metadata unwrap) is a string literal, else nil."
  [node]
  (let [n (unmeta node)]
    (when (= "str_lit" (:type n)) n)))

(defn- docstring-text
  "Unescaped string text of a `str_lit` node using `edn/read-string`, falling back
   to the raw UTF-8 slice if reading fails."
  [bytes str-node]
  (let [raw (utf8-slice bytes (:start_byte str-node) (:end_byte str-node))
        parsed (try (edn/read-string raw) (catch #?(:clj Throwable :cljs :default) _ nil))]
    (if (string? parsed) parsed raw)))

(defn- extract-req-names
  "Required namespace name strings from one `:require` spec CST node."
  [node]
  (let [n (unmeta node)]
    (case (:type n)
      "sym_lit"
      (if-let [s (simple-symbol-name n)] [s] [])

      "vec_lit"
      (if-let [s (simple-symbol-name (first (value-nodes n)))] [s] [])

      "list_lit"
      (let [[prefix & suffixes] (value-nodes n)
            p (simple-symbol-name prefix)]
        (if p
          (into []
                (keep (fn [sf]
                        (let [sf' (unmeta sf)]
                          (cond
                            (= "sym_lit" (:type sf'))
                            (when-let [s (simple-symbol-name sf')] (str p "." s))
                            (= "vec_lit" (:type sf'))
                            (when-let [s (simple-symbol-name (first (value-nodes sf')))] (str p "." s))))))
                suffixes)
          []))

      ("read_cond_lit" "splicing_read_cond_lit")
      (let [pairs (partition 2 (value-nodes n))
            branch (or (some (fn [[k v]] (when (= "clj" (kwd-name k)) v)) pairs)
                       (some (fn [[k v]] (when (= "default" (kwd-name k)) v)) pairs))
            b (when branch (unmeta branch))]
        (cond
          (nil? b) []
          (= "splicing_read_cond_lit" (:type n))
          (if (= "vec_lit" (:type b))
            (vec (mapcat extract-req-names (value-nodes b)))
            [])
          :else (extract-req-names b)))

      [])))

(defn- ns-requires
  "Required namespace name strings in order from `(ns ...)` CST `vnodes`."
  [vnodes]
  (->> (drop 2 vnodes)
       (map unmeta)
       (filter #(= "list_lit" (:type %)))
       (filter #(= "require" (kwd-name (first (value-nodes %)))))
       (mapcat (fn [clause] (mapcat extract-req-names (rest (value-nodes clause)))))
       distinct
       vec))

(defn- form-docstring-node
  "Docstring `str_lit` node in docstring position of `op-name` with value nodes
   `vnodes`, or nil."
  [op-name vnodes]
  (cond
    (= "ns" op-name) (str-lit-node (nth vnodes 2 nil))
    (contains? docstring-forms op-name) (str-lit-node (nth vnodes 2 nil))
    (= "def" op-name) (when (= 4 (count vnodes)) (str-lit-node (nth vnodes 2 nil)))
    :else nil))

(defn- form-elements
  "Extracts `[primary-el maybe-doc-el]` (without hashes) for one direct top-level
   CST node `outer`, or nil if it is not a recognized top-level form."
  [bytes outer]
  (let [form (unmeta outer)]
    (when (= "list_lit" (:type form))
      (let [vnodes (value-nodes form)
            [op name-node] vnodes
            op-name (simple-symbol-name op)
            sym-name (simple-symbol-name name-node)]
        (when (and op-name sym-name)
          (let [sel-key (cond
                          (= "ns" op-name) :ns
                          (contains? defn-forms op-name) :defn
                          (contains? def-forms op-name) :def
                          :else nil)]
            (when sel-key
              (let [start (:start_byte outer)
                    end (:end_byte outer)
                    slice (utf8-slice bytes start end)
                    doc-node (form-docstring-node op-name vnodes)
                    doc-lines (when doc-node (span-lines doc-node))
                    kind (if (= :ns sel-key) :ns :definition)
                    primary (cond-> {:name sym-name
                                     :form op-name
                                     :kind kind
                                     :selector-key sel-key
                                     :locator {sel-key sym-name}
                                     :lines (span-lines outer)
                                     :bytes [start end]
                                     :text slice
                                     ::doc-lines doc-lines}
                              (= :ns sel-key) (assoc :requires (ns-requires vnodes)))
                    doc-el (when doc-node
                             (let [doc-sel (if (= :ns sel-key) :ns-docstring :docstring)]
                               {:name sym-name
                                :form op-name
                                :kind :docstring
                                :selector-key doc-sel
                                :locator {doc-sel sym-name}
                                :lines doc-lines
                                :bytes [(:start_byte doc-node) (:end_byte doc-node)]
                                :text (docstring-text bytes doc-node)}))]
                (if doc-el [primary doc-el] [primary])))))))))

(defn- raw-elements
  "Extracts top-level direct elements (without `:hash`) from `text` and `cst`."
  [text cst]
  (let [bytes (utf8-bytes text)]
    (into [] (mapcat #(form-elements bytes %)) (root-children cst))))

(defn elements
  "All top-level direct Clojure elements of `text` in source order:
   `[{:name :form :kind :selector-key :locator :lines :bytes :hash :text ...}]`.
   Covers `:defn` (`defn`/`defn-`/`defmacro`), `:def`
   (`def`/`defonce`/`defprotocol`/`defrecord`/`deftype`/`defmulti`), `:ns` (`ns`
   with `:requires`), `:docstring` (docstring of `defn`/`defn-`/`defmacro`/
   `defprotocol` or 4-child `def`), and `:ns-docstring`. `cst` defaults to
   `(ts/parse-lang text \"clojure\")`."
  ([host text] (elements host text (ts/parse-lang text "clojure")))
  ([host text cst]
   (mapv (fn [el]
           (-> el
               (dissoc ::doc-lines)
               (assoc :hash (canon/digest host (:text el)))))
         (raw-elements text cst))))

(defn matching-elements
  "The elements of `elems` whose `:locator` equals the canonical single-key
   `selector-map` (`{:defn :def :ns :docstring :ns-docstring}`), in source order."
  [elems selector-map]
  (if-let [{:keys [key name]} (element-selector selector-map)]
    (let [target {key name}]
      (filterv #(= target (:locator %)) elems))
    []))

(defn code-outline
  "Compact structural summary of Clojure `text`:
   `{:ns str-or-nil :ns-docstring str-or-nil :requires [str...] :definitions [{:name :form :lines :has-docstring? :docstring-lines} ...]}`.
   `cst` defaults to `(ts/parse-lang text \"clojure\")`."
  ([text] (code-outline text (ts/parse-lang text "clojure")))
  ([text cst]
   (let [raw (raw-elements text cst)
         ns-el (first (filter #(= :ns (:kind %)) raw))
         ns-doc-el (first (filter #(= :ns-docstring (:selector-key %)) raw))
         defs (into []
                    (keep (fn [el]
                            (when (= :definition (:kind el))
                              (let [dl (::doc-lines el)]
                                {:name (:name el)
                                 :form (:form el)
                                 :lines (:lines el)
                                 :has-docstring? (some? dl)
                                 :docstring-lines dl}))))
                    raw)]
     {:ns (:name ns-el)
      :ns-docstring (:text ns-doc-el)
      :requires (vec (or (:requires ns-el) []))
      :definitions defs})))

(defn definitions
  "All top-level Clojure definitions of `text`, in source order, as
   `[{:name :form :kind :locator :lines :bytes :hash}]`. `cst` is the
   `parse-lang` result `[root]`; without it the tree-sitter pod is asked for the
   Clojure CST. Only direct `defn`, `defn-` and `defmacro` forms are selected;
   discarded, quoted, reader-conditional and nested forms are not."
  ([host text] (definitions host text (ts/parse-lang text "clojure")))
  ([host text cst]
   (into []
         (keep (fn [el]
                 (when (= :defn (:selector-key el))
                   (select-keys el [:name :form :kind :locator :lines :bytes :hash]))))
         (elements host text cst))))

(defn matching
  "The definitions of `defs` whose name is the selector's, in source order."
  [defs selector-map]
  (if-let [name (selector selector-map)]
    (filterv #(= name (:name %)) defs)
    []))

(defn resolve
  "Resolves `selector-map` against `defs`: `{:status :unresolved}`, or
   `{:status :resolved :definition d}`, or `{:status :ambiguous :candidates
   [d …]}` with every definition of that name (none is chosen)."
  [defs selector-map]
  (let [found (matching defs selector-map)]
    (cond
      (empty? found) {:status :unresolved}
      (= 1 (count found)) {:status :resolved :definition (first found)}
      :else {:status :ambiguous :candidates found})))

(defn read-locator
  "The inner `locator` of `(at path & locator)` declared at `at`, when it is a Clojure
   element selector, as `{:kind :definition|:ns|:docstring :locator selector}`; nil when
   its first element is a vector (a form this language does not read); raises
   `declare/bad-locator` for any other form."
  [at path locator]
  (let [[v] locator
        malformed (fn [why] (language/malformed at path locator why))]
    (cond
      (map? v)
      (do (when-not (= 1 (count locator)) (malformed "a Clojure selector is the whole locator"))
          (let [sel (element-selector v)]
            (when-not sel
              (malformed "the Clojure selector must be {:defn \"name\"}, {:def \"name\"}, {:ns \"name\"}, {:docstring \"name\"}, or {:ns-docstring \"name\"} with a non-blank name"))
            {:kind (case (:key sel)
                     (:defn :def) :definition
                     :ns :ns
                     (:docstring :ns-docstring) :docstring)
             :locator v}))

      (not (vector? v))
      (malformed "a Clojure file anchors whole or by {:defn \"name\"}, {:def \"name\"}, {:ns \"name\"}, {:docstring \"name\"}, or {:ns-docstring \"name\"}")

      :else nil)))

(defn- clojure-path? [path] (boolean (re-find #"(?i)\.(clj|cljc)$" path)))

(def language
  "Clojure (`.clj`, `.cljc`) as a `kimun.kernel.trees.language` map: the top-level
   elements of `elements` selected by `{:defn :def :ns :docstring :ns-docstring}`,
   none when the tree-sitter pod is not there; duplicates are ambiguous. The inner
   text of a docstring (`:content`) is its string, read, starting on the line of
   its opening quote."
  {:id :clojure
   :accepts? clojure-path?
   :locator read-locator
   :parts (fn [host text] (when (ts/available?) (elements host text)))
   :find matching-elements
   :content (fn [_ part]
              (when (= :docstring (:kind part))
                {:text (:text part) :line (first (:lines part))}))
   :unsupported "a Clojure file anchors whole or by {:defn :def :ns :docstring :ns-docstring}; this locator is not a structural Clojure anchor"})
