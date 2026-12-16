(ns kimun.markdown.blocks
  "Top-level block view of a Markdown text for the models surface: the same
   segmentation sldb v1 took from markdown-it (`front_matter`, `heading`,
   `paragraph`, `fence`, `bullet_list`, `ordered_list`, `table`,
   `blockquote`, `hr`), each block as
   `{:type :tag :content :map [start end) :children}` with line numbers into
   the original text, so a field can capture the exact source lines.

   `parse` segments with the tree-sitter pod (`kimun.kernel.ports.treesitter`,
   decision 29) and with nothing else: decision 11 of 2026-12-01 retired the
   in-process parser and the differential oracle (R2 §5 fase 1) it fed, so
   Markdown has one reading, not two. Without the pod, or when the pod reads a
   block kind with no counterpart here, there is no segmentation and
   `:markdown/parser-unavailable` raises with the reason."
  (:require [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.ports.interface.treesitter :as ts]))

(def ^:private heading-re #"^ {0,3}(#{1,6})(?:[ \t]+(.*?))?(?:[ \t]+#+)?[ \t]*$")
(def ^:private fence-re #"^ {0,3}(`{3,}|~{3,})(.*)$")
(def ^:private bullet-re #"^( {0,3})([-*+])([ \t]+|$)(.*)$")
(def ^:private ordered-re #"^( {0,3})(\d{1,9})([.)])([ \t]+|$)(.*)$")

(defn- blank? [l] (str/blank? l))
(defn- item-start [l] (or (re-matches bullet-re l) (re-matches ordered-re l)))
(defn- inline [content] {:type "inline" :tag "" :content content :children []})

(defn- cells [line]
  (let [t (str/trim line)
        t (if (str/starts-with? t "|") (subs t 1) t)
        t (if (and (str/ends-with? t "|") (not (str/ends-with? t "\\|"))) (subs t 0 (dec (count t))) t)]
    (mapv #(str/trim (str/replace % "\\|" "|")) (str/split t #"(?<!\\)\|" -1))))

(defn- row [tag line]
  {:type "tr" :tag "tr" :content "" :children (mapv (fn [c] {:type tag :tag tag :content "" :children [(inline c)]}) (cells line))})

(defn- list-items [lines i end]
  (let [starts (filterv #(and (item-start (nth lines %)) (not (re-find #"^(?: {2,}|\t)" (nth lines %)))) (range i end))]
    (mapv (fn [s e]
            (let [first-line (last (item-start (nth lines s)))
                  more (->> (subvec lines (inc s) e) (remove blank?) (map str/trim))
                  text (str/join "\n" (cons first-line more))]
              {:type "list_item" :tag "li" :content "" :map [s e]
               :children [{:type "paragraph" :tag "p" :content "" :children [(inline text)]}]}))
          starts (concat (rest starts) [end]))))

;; ------------------------------------------------------------ pod (M layer)

(defn- pod-type
  "Native `:type` for a pod block kind, `::list` for lists (the marker decides
   bullet vs ordered), or nil when the kind has no counterpart here."
  [t]
  (case t
    ("minus_metadata" "plus_metadata") "front_matter"
    ("atx_heading" "setext_heading") "heading"
    "paragraph" "paragraph"
    ("fenced_code_block" "indented_code_block") "fence"
    "block_quote" "blockquote"
    "list" ::list
    "thematic_break" "hr"
    "pipe_table" "table"
    ("html_block" "link_reference_definition") "paragraph"
    nil))

(defn- heading-range [lines i j]
  (let [line (nth lines i)]
    (if-let [[_ hs txt] (re-matches heading-re line)]
      {:type "heading" :tag (str "h" (count hs)) :content "" :map [i j]
       :children [(inline (str/trim (or txt "")))]}
      (let [under (nth lines (dec j))
            tag (if (re-matches #"^ {0,3}=+[ \t]*$" under) "h1" "h2")]
        {:type "heading" :tag tag :content "" :map [i j]
         :children [(inline (str/join "\n" (map str/trim (subvec lines i (dec j)))))]}))))

(defn- fence-range [lines i j]
  (if-let [[_ f] (re-matches fence-re (nth lines i))]
    (let [close (re-pattern (str "^ {0,3}" (java.util.regex.Pattern/quote (str (first f))) "{" (count f) ",}[ \\t]*$"))
          closed? (and (< i (dec j)) (re-matches close (nth lines (dec j))))
          body (subvec lines (inc i) (if closed? (dec j) j))]
      {:type "fence" :tag "code"
       :content (if (seq body) (str (str/join "\n" body) "\n") "")
       :map [i j] :children []})
    (let [body (mapv #(str/replace % #"^(?: {1,4}|\t)" "") (subvec lines i j))]
      {:type "fence" :tag "code"
       :content (if (seq body) (str (str/join "\n" body) "\n") "")
       :map [i j] :children []})))

(defn- paragraph-range [lines i j]
  (let [text (str/join "\n" (map str/trim (subvec lines i j)))]
    {:type "paragraph" :tag "p" :content "" :map [i j] :children [(inline text)]}))

(defn- quote-range [lines i j]
  (let [inner (map #(str/replace % #"^ {0,3}> ?" "") (subvec lines i j))
        paras (->> (partition-by blank? inner) (remove #(blank? (first %)))
                   (mapv (fn [ls] {:type "paragraph" :tag "p" :content ""
                                   :children [(inline (str/join "\n" (map str/trim ls)))]})))]
    {:type "blockquote" :tag "blockquote" :content "" :map [i j] :children paras}))

(defn- table-range [lines i j]
  {:type "table" :tag "table" :content "" :map [i j]
   :children [{:type "thead" :tag "thead" :content "" :children [(row "th" (nth lines i))]}
              {:type "tbody" :tag "tbody" :content ""
               :children (mapv #(row "td" (nth lines %)) (range (+ i 2) j))}]})

(defn- list-range [lines i j type]
  (let [end (loop [e j] (if (and (> e i) (blank? (nth lines (dec e)))) (recur (dec e)) e))]
    {:type type :tag (if (= type "bullet_list") "ul" "ol") :content ""
     :map [i end] :children (list-items lines i end)}))

(defn- pod-block [lines node]
  (let [[i j] (ts/block-span node)
        t (pod-type (:type node))]
    (cond
      (nil? t) nil
      (= t "front_matter") {:type "front_matter" :tag ""
                             :content (str/join "\n" (subvec lines (inc i) (max (inc i) (dec j))))
                             :map [i j] :children []}
      (= t "heading") (heading-range lines i j)
      (= t "paragraph") (paragraph-range lines i j)
      (= t "fence") (fence-range lines i j)
      (= t "blockquote") (quote-range lines i j)
      (= t "hr") {:type "hr" :tag "hr" :content "" :map [i j] :children []}
      (= t "table") (table-range lines i j)
      (= t ::list) (list-range lines i j (if (re-matches ordered-re (nth lines i)) "ordered_list" "bullet_list")))))

(defn- unavailable!
  "Raise `:markdown/parser-unavailable` (the typed error of decision 29, the
   same one `kimun.lib.markdown.cst-ast` raises) for `reason`, with `data`
   saying what the reader needs to fix. There is no other reader to fall back
   to (decision 11), so every path that cannot segment asks here."
  [reason msg data]
  (err/raise :markdown/parser-unavailable msg (assoc data :reason reason)))

(defn parse-pod
  "Blocks of `text` from the pod's `blocks` segmentation (R2 §5 fase 1).
   Raises `:markdown/parser-unavailable` with `:reason :pod-missing` when the
   pod is not available, and with `:reason :unknown-block-kind` (and the kind
   in `:kind`) when the pod reads a block kind `pod-type` has no counterpart
   for. An exception the pod itself throws propagates unchanged: only the two
   gaps above belong to this namespace."
  [text]
  (when-not (ts/available?)
    (unavailable! :pod-missing
                  (ts/missing-pod-message)
                  (ts/unavailable-data)))
  (let [lines (ts/source-lines text)
        read (fn [node]
               (or (pod-block lines node)
                   (unavailable! :unknown-block-kind
                                 (str "Markdown is read only with the tree-sitter pod, and it read a"
                                      " block kind this namespace has no counterpart for: "
                                      (pr-str (:type node)) ". The pod decides the segmentation:"
                                      " declare the kind in `pod-type` instead of reading the text again")
                                 {:kind (:type node) :hint "declare the kind in `pod-type`"})))]
    (mapv read (ts/blocks (ts/with-final-newline text)))))

(defn parse
  "The top-level blocks of Markdown `text`, in order, from the tree-sitter pod
   (decisions 29 and 11): `parse-pod`, raises and all. There is no in-process
   parser left, so without the pod `:markdown/parser-unavailable` is the
   answer, never a second reading."
  [text]
  (parse-pod text))

(defn text-of
  "v1's `get_text`: a node's own content when it has one, else its children's
   texts concatenated."
  [node]
  (if (seq (:content node)) (:content node) (apply str (map text-of (:children node)))))

(defn leaf-text
  "Text of the first descendant that carries content (the block's inline), or nil."
  [node]
  (if (seq (:content node)) (:content node) (some leaf-text (:children node))))

(defn rows
  "The `tr` rows of a table block, header first."
  [table]
  (vec (mapcat (fn [c] (if (= "tr" (:type c)) [c] (filter #(= "tr" (:type %)) (:children c)))) (:children table))))
