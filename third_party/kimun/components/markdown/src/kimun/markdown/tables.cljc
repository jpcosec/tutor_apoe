(ns kimun.markdown.tables
  "Markdown pipe tables read from the tree-sitter CST (`pipe_table` of the pod's
   block grammar, `kimun.kernel.ports.treesitter/parse-block`): no table syntax is
   parsed here. The profile keeps a table whole, as an `:opaque` block of format
   `markdown/table` (`kimun.lib.markdown.profile`); this namespace is what goes
   deeper when a case or a model declares it (docs/v2/04 §7.1):

   - `read-table`: the header and the rows of a table's text as cell strings,
     what a reader sees as `:tables` (`kimun.lib.declare.reading`);
   - `language`: the table as a `kimun.kernel.trees.language` reached only
     through `{:in :table}` after the opaque block of a table (it accepts no
     path). Its locator is `{:row N}` (the N-th data row, 1-based: the header
     row and the delimiter row are not data rows) or `{:row N :col \"Header\"}`
     (the cell of that row under that header). A row's text is its source line;
     a cell's text is its content, trimmed. The hash is
     `kimun.kernel.base.canon/digest` of that text. A header that occurs twice
     makes its cells ambiguous."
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

(defn- find-table
  "The first `pipe_table` node under `node`, depth first, or nil."
  [node]
  (if (= "pipe_table" (:type node))
    node
    (some find-table (:children node))))

(defn- cells
  "The trimmed texts of the `pipe_table_cell` children of the row `node`."
  [bytes node]
  (mapv #(str/trim (code/node-text bytes %))
        (filter #(= "pipe_table_cell" (:type %)) (:children node))))

(defn read-table
  "The first pipe table of the Markdown `text` as `{:header [s …] :rows [{:cells
   [s …] :line l :text row-line} …]}` (`l` the 0-based line of the row in
   `text`), or nil when `text` holds no pipe table. Needs the pod."
  [text]
  (let [text (ts/with-final-newline text)
        bytes (utf8-bytes text)]
    (when-let [t (find-table (first (ts/parse-block text)))]
      (let [kids (:children t)
            header (some #(when (= "pipe_table_header" (:type %)) %) kids)]
        {:header (if header (cells bytes header) [])
         :rows (vec (for [r kids
                          :when (= "pipe_table_row" (:type r))]
                      {:cells (cells bytes r)
                       :line (first (:start_point r))
                       :text (str/trimr (code/node-text bytes r))}))}))))

(defn parts
  "The parts of the table in `text`: one `{:locator {:row N} :kind :row}` per data
   row and one `{:locator {:row N :col h} :kind :cell}` per cell under a header
   `h`, each with `:lines`, `:text` and `:hash`; nil when there is no table."
  [host text]
  (when-let [{:keys [header rows]} (read-table text)]
    (vec (mapcat (fn [n {:keys [cells line] :as r}]
                   (let [lines [line (inc line)]]
                     (cons {:locator {:row n} :kind :row :lines lines
                            :text (:text r) :hash (canon/digest host (:text r))}
                           (for [[h c] (map vector header cells)]
                             {:locator {:row n :col h} :kind :cell :lines lines
                              :text c :hash (canon/digest host c)}))))
                 (iterate inc 1) rows))))

(defn read-locator
  "The inner `locator` of a `{:in :table}` step declared at `at`, as `{:kind
   :row|:cell :locator l}`; raises `declare/bad-locator` for any other form."
  [at path locator]
  (let [[v & more] locator
        malformed (fn [why] (language/malformed at path locator why))]
    (when (or more (not (map? v)) (not (contains? #{#{:row} #{:row :col}} (set (keys v))))
              (not (pos-int? (:row v))) (and (contains? v :col) (not (string? (:col v)))))
      (malformed "a table locator is {:row N} or {:row N :col \"Header\"}, N >= 1 a data row"))
    {:kind (if (contains? v :col) :cell :row) :locator v}))

(def language
  "A Markdown pipe table as a `kimun.kernel.trees.language` map, reached only
   through `{:in :table}` (it accepts no path): rows and cells of `parts`, none
   when the pod is not there."
  {:id :table
   :accepts? (constantly false)
   :locator read-locator
   :parts (fn [host text]
            (when (ts/available?)
              (try (parts host text)
                   (catch #?(:clj Exception :cljs :default) _ nil))))
   :find (fn [ps locator] (filterv #(= locator (:locator %)) ps))
   :unsupported "a table is anchored through its Markdown block: … {:type :opaque :n N} {:in :table} {:row N :col \"Header\"}"})
