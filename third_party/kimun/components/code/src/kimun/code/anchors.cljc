(ns kimun.code.anchors
  "ONE generic tree-sitter adapter for the code languages (Python, JavaScript,
   TypeScript, TSX, SQL), parameterized by the declarative table of each grammar
   (`kimun.code.grammars`); SLDB_1/sala/2026-12-02-migracion-kimun/como-funciona.md
   §4 points 1 and 2. A grammar is added with a table, never with code here.

   It reads the CST the pod gives (`kimun.kernel.ports.treesitter/parse-lang`) into
   SYMBOLS: the definitions directly at the top of the file, and the members of a
   container (a class, a table) one level down each time, recursively. A symbol's
   `:path` is its name qualified by its containers with dots (`Foo.method`,
   `orders.id`); a function nested in a function is also a symbol
   (`outer.inner`). Definitions inside other statements (an `if`, a `try`) are
   not symbols.

   As a `kimun.kernel.trees.language` (`language`), the uniform selector is
   `{:symbol \"Foo.method\"}` (the whole definition, decorators, `export` and
   `const` included) or `{:docstring \"Foo.method\"}` (its docstring). The hash
   of a part is `kimun.kernel.base.canon/digest` of its exact source text (of the
   docstring's value for a docstring), its lines `[start end)` from 0, as in
   `kimun.clojure.interface`. A path that occurs twice (a property and its
   setter) is ambiguous and nothing is chosen.

   `code-outline` is what a reader sees of a code file (`kimun.lib.declare.reading`):
   the module docstring, the imports and every symbol with its kind, lines,
   signature and docstring. Pure over the CST but for the pod call."
  (:require [clojure.string :as str]
            [kimun.base.interface.canon :as canon]
            [kimun.ports.interface.hash :as hash]
            [kimun.ports.interface.treesitter :as ts]
            [kimun.trees.interface.language :as language]
            [kimun.code.grammars :as grammars]))

;; --- text --------------------------------------------------------------------------

(defn- utf8-bytes
  "The UTF-8 bytes of `text` (CLJS: `TextEncoder` or the Node helper)."
  [text]
  #?(:clj (.getBytes ^String text java.nio.charset.StandardCharsets/UTF_8)
     :cljs (if (exists? js/TextEncoder)
             (.encode (js/TextEncoder.) text)
             (hash/utf8-bytes text))))

(defn- utf8-slice
  "The text of UTF-8 bytes `[start end)` of `bytes`."
  [bytes start end]
  #?(:clj (String. ^bytes bytes (int start) (int (- end start))
                   java.nio.charset.StandardCharsets/UTF_8)
     :cljs (let [view (.subarray bytes (int start) (int end))]
             (if (exists? js/TextDecoder)
               (.decode (js/TextDecoder. "utf-8") view)
               (.toString view "utf8")))))

(defn node-text
  "The exact source text of CST `node` in the UTF-8 `bytes` of the file."
  [bytes node]
  (utf8-slice bytes (:start_byte node) (:end_byte node)))

(defn span-lines
  "The half-open `[start end)` 0-based line range of CST `node`."
  [node]
  (let [[sr _] (:start_point node)
        [er ec] (:end_point node)]
    [(long sr) (long (if (zero? ec) er (inc er)))]))

(defn cleandoc
  "`s` with the indentation of a docstring removed, as Python's `inspect.cleandoc`:
   the first line left-trimmed, the common indentation of the others removed, and
   blank lines at both ends dropped."
  [s]
  (let [lines (str/split-lines (str/replace s "\t" "        "))
        indent (fn [l] (count (re-find #"^ *" l)))
        margin (some->> (rest lines) (remove str/blank?) seq (map indent) (apply min))
        body (cons (str/triml (or (first lines) ""))
                   (map #(if (str/blank? %) "" (subs % (min (count %) (or margin 0)))) (rest lines)))]
    (->> body (drop-while str/blank?) reverse (drop-while str/blank?) reverse (str/join "\n"))))

;; --- CST ---------------------------------------------------------------------------

(defn named-children
  "The named children of CST `node`, in source order."
  [node]
  (filterv :named (:children node)))

(defn field-child
  "The first child of `node` in field `f`, or nil."
  [node f]
  (some #(when (= f (:field %)) %) (:children node)))

(defn field-children
  "The children of `node` in field `f`, in source order."
  [node f]
  (filterv #(= f (:field %)) (:children node)))

(defn- root-of
  "The root node of a `parse-lang` result (`[root]` or the root itself)."
  [cst]
  (if (vector? cst) (first cst) cst))

(defn string-value
  "The value of the string literal `node`: the text between its delimiters
   (`string_start`/`string_end` when the grammar has them, else one matching
   quote at each end), the parts of a concatenated string joined."
  [bytes node]
  (let [kids (:children node)
        start (some #(when (= "string_start" (:type %)) %) kids)
        end (some #(when (= "string_end" (:type %)) %) kids)
        strings (filterv #(#{"string"} (:type %)) kids)]
    (cond
      (and start end) (utf8-slice bytes (:end_byte start) (:start_byte end))
      (and (= "concatenated_string" (:type node)) (seq strings)) (apply str (map #(string-value bytes %) strings))
      :else (let [t (node-text bytes node)
                  q (first t)]
              (if (and (>= (count t) 2) (contains? #{\" \' \`} q) (= q (last t)))
                (subs t 1 (dec (count t)))
                t)))))

(defn- pick
  "The child of `node` the rule `{:field f}` or `{:child-type t}` names, or nil."
  [node {:keys [field child-type]}]
  (cond
    field (field-child node field)
    child-type (some #(when (= child-type (:type %)) %) (named-children node))))

(defn- definition-spec
  "The `:definitions` spec of `table` for `node` when it is a definition, else nil."
  [table node]
  (when-let [spec (get-in table [:definitions (:type node)])]
    (if-let [[f types] (:when spec)]
      (when (contains? types (:type (field-child node f))) spec)
      spec)))

(defn unwrap
  "`{:outer o :node d :spec s :wrappers [w …]}` when CST `node` is a definition
   of `table` or wraps exactly one (decorators, `export`, `const`): `o` is
   `node`, `d` the definition; else nil."
  [table node]
  (loop [n node, wrappers []]
    (if-let [spec (definition-spec table n)]
      {:outer node :node n :spec spec :wrappers wrappers}
      (when-let [w (get-in table [:wrappers (:type n)])]
        (let [inner (if (:field w)
                      (field-child n (:field w))
                      (let [cs (filterv #(contains? (:child-types w) (:type %)) (named-children n))]
                        (when (= 1 (count cs)) (first cs))))]
          (when inner (recur inner (conj wrappers n))))))))

;; --- symbols -----------------------------------------------------------------------

(defn- first-statement
  "The first named child of `node` that is not a comment."
  [node]
  (first (remove #(= "comment" (:type %)) (named-children node))))

(defn- leading-blank-lines
  "How many lines `cleandoc` drops at the start of `s`: the blank lines before
   its first non-blank one."
  [s]
  (count (take-while str/blank? (butlast (str/split s #"\n" -1)))))

(defn- first-string-doc
  "`{:node n :text s :text-line l}` when the first statement of `body` is a
   string literal, `l` the 0-based line of the file where `s` starts."
  [table bytes body]
  (when-let [stmt (first-statement body)]
    (when (= "expression_statement" (:type stmt))
      (let [kids (named-children stmt)]
        (when (and (= 1 (count kids)) (contains? (:string-types table) (:type (first kids))))
          (let [raw (string-value bytes (first kids))]
            {:node stmt :text (cleandoc raw)
             :text-line (+ (first (:start_point stmt)) (leading-blank-lines raw))}))))))

(defn- strip-comment
  "The text of a doc comment without its delimiters (`/** … */`, ` * `, `--`, `//`, `#`)."
  [t]
  (->> (str/split-lines (-> t (str/replace #"^/\*+" "") (str/replace #"\*+/$" "")))
       (map #(-> % (str/replace #"^\s*\*\s?" "") (str/replace #"^\s*(--|//|#)\s?" "") str/trimr))
       (str/join "\n")))

(defn- leading-comment-doc
  "`{:node n :lines [s e] :text s}` of the comments of `types` right above
   `siblings[i]` (no blank line between), when the nearest starts with one of
   `prefixes`; only the run of comments that start with a prefix counts."
  [{:keys [types prefixes]} bytes siblings i]
  (let [doc? (fn [n] (and (contains? types (:type n))
                          (some #(str/starts-with? (node-text bytes n) %) prefixes)))
        run (loop [j (dec i), below (nth siblings i), out ()]
              (if (neg? j)
                out
                (let [c (nth siblings j)]
                  (if (and (doc? c) (>= (first (:end_point c)) (dec (first (:start_point below)))))
                    (recur (dec j) c (cons c out))
                    out))))]
    (when (seq run)
      (let [raw (str/join "\n" (map #(strip-comment (node-text bytes %)) run))
            first-line (first (span-lines (first run)))]
        {:lines [first-line (second (span-lines (last run)))]
         :bytes [(:start_byte (first run)) (:end_byte (last run))]
         :text (cleandoc raw)
         :text-line (+ first-line (leading-blank-lines raw))}))))

(defn- docstring-of
  "`{:lines :bytes :text :text-line}` (`:text-line` the 0-based line of the file
   where `:text` starts) of the docstring of the definition `d` (`unwrap`) at
   `siblings[i]`, or nil."
  [table bytes d siblings i]
  (let [{:keys [strategy] :as rule} (:docstring table)]
    (case strategy
      :first-string (when-let [body (pick (:node d) (or (:body (:spec d)) {:field "body"}))]
                      (when-let [{:keys [node text text-line]} (first-string-doc table bytes body)]
                        {:lines (span-lines node) :bytes [(:start_byte node) (:end_byte node)] :text text
                         :text-line text-line}))
      :leading-comment (leading-comment-doc rule bytes siblings i)
      nil)))

(defn- collapse
  "`s` with its whitespace runs as one space and none inside brackets."
  [s]
  (-> s
      (str/replace #"\s+" " ")
      (str/replace #"([\(\[])\s+" "$1")
      (str/replace #",?\s+([\)\]])" "$1")))

(defn- signature-of
  "The signature of definition node `n` named `name`: the name followed by the
   text from the first to the last of the `:signature` fields present (in `n`
   or in its `value`, for `const f = (…) => …`), whitespace collapsed; nil when
   none is present."
  [table bytes n name]
  (let [fields (:signature table)
        holder (if (some #(field-child n %) fields) n (field-child n "value"))
        present (when holder (keep #(field-child holder %) fields))]
    (when (seq present)
      (str name (collapse (utf8-slice bytes (:start_byte (first present)) (:end_byte (last present))))))))

(defn- name-of
  "The name of definition `d`, or nil when it has none."
  [bytes d]
  (some->> (pick (:node d) (or (:name (:spec d)) {:field "name"}))
           (node-text bytes)
           str/trim
           not-empty))

(defn- decorators-of
  "The decorator texts (without `@`) of the wrappers and the node of `d`."
  [bytes d]
  (->> (conj (:wrappers d) (:node d))
       (mapcat :children)
       (filter #(= "decorator" (:type %)))
       (mapv #(str/replace (node-text bytes %) #"^@\s*" ""))))

(defn- walk
  "The raw symbols of the `siblings` nodes under the container `parent`
   (`{:path :kind}` or nil at the top), recursively, in source order."
  [table bytes siblings parent]
  (into []
        (mapcat
         (fn [i]
           (when-let [d (unwrap table (nth siblings i))]
             (when-let [nm (name-of bytes d)]
               (let [kind (let [k (:kind (:spec d))]
                            (get-in table [:member-kinds (:kind parent) k] k))
                     path (if parent (str (:path parent) "." nm) nm)
                     outer (:outer d)
                     body (some->> (:body (:spec d)) (pick (:node d)))
                     sym {:name nm
                          :path path
                          :kind kind
                          :parent (:path parent)
                          :lines (span-lines outer)
                          :bytes [(:start_byte outer) (:end_byte outer)]
                          :text (node-text bytes outer)
                          :signature (signature-of table bytes (:node d) nm)
                          :doc (docstring-of table bytes d siblings i)
                          :decorators (decorators-of bytes d)
                          ::node (:node d)}]
                 (cons sym (when body (walk table bytes (named-children body) {:path path :kind kind}))))))))
        (range (count siblings))))

(defn parse
  "The CST of `text` under the grammar of `table`."
  [table text]
  (ts/parse-lang text (:grammar table)))

(defn symbols
  "The symbols of `text` (see the namespace docstring) under `table`, in source
   order: `[{:name :path :kind :parent :lines :bytes :text :signature :doc
   :decorators}]`, `:doc` `{:lines :bytes :text}` or nil. `cst` defaults to
   `parse`."
  ([table text] (symbols table text (parse table text)))
  ([table text cst]
   (mapv #(dissoc % ::node) (walk table (utf8-bytes text) (named-children (root-of cst)) nil))))

(defn imports
  "The module names the top-level imports of `text` name, in source order,
   distinct. `cst` defaults to `parse`."
  ([table text] (imports table text (parse table text)))
  ([table text cst]
   (let [bytes (utf8-bytes text)]
     (->> (named-children (root-of cst))
          (mapcat (fn [n]
                    (when-let [{:keys [fields module]} (get-in table [:imports (:type n)])]
                      (if module
                        [module]
                        (for [f fields
                              c (field-children n f)
                              :let [named (or (field-child c "name") c)]]
                          (if (contains? (:string-types table) (:type named))
                            (string-value bytes named)
                            (node-text bytes named)))))))
          distinct
          vec))))

(defn module-docstring
  "The docstring of the file (`:first-string` grammars only), or nil."
  ([table text] (module-docstring table text (parse table text)))
  ([table text cst]
   (when (= :first-string (get-in table [:docstring :strategy]))
     (:text (first-string-doc table (utf8-bytes text) (root-of cst))))))

(defn elements
  "The anchorable parts of `text` under `table`: one `{:locator {:symbol path}
   :kind :definition :symbol-kind k :name :lines :bytes :hash :text}` per symbol
   and one `{:locator {:docstring path} :kind :docstring … :text-line l}` per
   docstring (`l` the 0-based line where its cleaned `:text` starts), in source
   order."
  ([host table text] (elements host table text (parse table text)))
  ([host table text cst]
   (into []
         (mapcat (fn [{:keys [path kind doc] :as s}]
                   (cons (-> (select-keys s [:name :lines :bytes :text])
                             (assoc :locator {:symbol path} :kind :definition :symbol-kind kind
                                    :hash (canon/digest host (:text s))))
                         (when doc
                           [(-> (select-keys doc [:lines :bytes :text :text-line])
                                (assoc :name (:name s) :locator {:docstring path} :kind :docstring
                                       :symbol-kind kind :hash (canon/digest host (:text doc))))]))))
         (symbols table text cst))))

(defn code-outline
  "What a reader sees of a code file: `{:language id :docstring s-or-nil
   :imports [s …] :symbols [{:name :path :kind :parent :lines :signature
   :docstring :decorators} …]}`. `cst` defaults to `parse`."
  ([table text] (code-outline table text (parse table text)))
  ([table text cst]
   {:language (:id table)
    :docstring (module-docstring table text cst)
    :imports (imports table text cst)
    :symbols (mapv (fn [s]
                     (-> (select-keys s [:name :path :kind :parent :lines :signature :decorators])
                         (assoc :docstring (:text (:doc s)))))
                   (symbols table text cst))}))

(defn top-level-blocks
  "The top-level nodes of `text` as `{:kind :lines :hash :bytes}` (`:kind` the
   symbol kind, `:import`, `:comment` or `:form`), for `kimun.lib.analysis.ast-compact`."
  [host table text]
  (let [bytes (utf8-bytes text)]
    (mapv (fn [n]
            {:kind (cond
                     (unwrap table n) (:kind (:spec (unwrap table n)))
                     (get-in table [:imports (:type n)]) :import
                     (= "comment" (:type n)) :comment
                     :else :form)
             :lines (span-lines n)
             :hash (canon/digest host (node-text bytes n))
             :bytes (- (:end_byte n) (:start_byte n))})
          (named-children (root-of (parse table text))))))

;; --- language ----------------------------------------------------------------------

(defn extension
  "The lower-case extension of `path` without the dot, or nil."
  [path]
  (some-> (re-find #"\.([A-Za-z0-9]+)$" (str path)) second str/lower-case))

(defn table-for
  "The table of `tables` (default `grammars/all`) whose extensions include `path`'s, or nil."
  ([path] (table-for grammars/all path))
  ([tables path]
   (let [ext (extension path)]
     (some #(when (contains? (:extensions %) ext) %) tables))))

(def selector-keys
  "The keys of the uniform code selector."
  #{:symbol :docstring})

(defn selector
  "`{:key k :path p}` when `locator` is `{:symbol p}` or `{:docstring p}` with a
   non-blank string `p`, else nil."
  [locator]
  (when (and (map? locator) (= 1 (count locator)))
    (let [[k v] (first locator)]
      (when (and (contains? selector-keys k) (string? v) (not (str/blank? v)))
        {:key k :path v}))))

(defn matching-elements
  "The parts of `parts` whose `:locator` is `locator`, in source order."
  [parts locator]
  (if (selector locator) (filterv #(= locator (:locator %)) parts) []))

(defn read-locator
  "The inner `locator` of `(at path & locator)` declared at `at` as
   `{:kind :definition|:docstring :locator l}` when it is the uniform code
   selector; nil when its first element is a vector (not a code form); raises
   `declare/bad-locator` for any other form."
  [at path locator]
  (let [[v] locator]
    (cond
      (map? v)
      (do (when-not (= 1 (count locator))
            (language/malformed at path locator "a code selector is the whole locator"))
          (let [sel (selector v)]
            (when-not sel
              (language/malformed at path locator "the code selector is {:symbol \"Class.method\"} or {:docstring \"Class.method\"} with a non-blank path"))
            {:kind (if (= :symbol (:key sel)) :definition :docstring) :locator v}))

      (vector? v) nil

      :else
      (language/malformed at path locator "a code file anchors whole or by {:symbol \"Class.method\"} or {:docstring \"Class.method\"}"))))

(defn language
  "The `kimun.kernel.trees.language` map of the grammar `table`: the parts are
   `elements`, none when the pod is not there or does not know the grammar; the
   inner text of a docstring part (`:content`) is its cleaned text."
  [table]
  (let [exts (:extensions table)]
    {:id (:id table)
     :accepts? (fn [path] (contains? exts (extension path)))
     :locator read-locator
     :parts (fn [host text]
              (when (ts/available?)
                (try (elements host table text)
                     (catch #?(:clj Exception :cljs :default) _ nil))))
     :find matching-elements
     :content (fn [_ part]
                (when (= :docstring (:kind part))
                  {:text (:text part) :line (:text-line part)}))
     :unsupported (str "a " (name (:id table)) " file anchors whole or by {:symbol \"Class.method\"} or {:docstring \"Class.method\"}")}))

(def languages
  "The language maps of every grammar of `grammars/all`, in order."
  (mapv language grammars/all))
