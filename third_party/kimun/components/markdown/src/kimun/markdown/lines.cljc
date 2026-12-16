(ns kimun.markdown.lines
  "Pure text utilities over the lines of a Markdown text, and the SLDB-MD
   profile's rules for what a *single line* looks like (docs/v2/04 §3.1).
   None of this segments a document: the tree-sitter pod does
   (`kimun.lib.markdown.cst-ast`). These are the per-line facts the closed
   profile adds on top of the pod's CST — a line starting with `<` is html, a
   line starting with `|` is a table, there are no `1)` lists — and the
   helpers that keep a trailing \\r so CRLF text round-trips byte for byte."
  (:require [clojure.string :as str]))

(def ^:private re-blank   #"^\s*$")
(def ^:private re-fence
  "A fence opening line as CommonMark (and the pod) reads it: a backtick fence's info
   string may not hold a backtick, a tilde fence's may (2026-12-15: treating both alike
   left `~~~ a`b` unescaped as a paragraph that the pod then read as a fence)."
  #"^ {0,3}(?:(`{3,})([^`]*)|(~{3,})(.*))$")
(def ^:private re-heading #"^ {0,3}#{1,6}( |$).*")
(def ^:private re-break   #"^ {0,3}([-*_])( *\1){2,} *$")
(def ^:private re-quote   #"^ {0,3}>.*")
(def ^:private re-list    #"^( {0,3})([-*+]|\d{1,9}\.)( |$).*")
(def ^:private re-html    #"^ {0,3}<[A-Za-z/!?].*")
(def ^:private re-table   #"^ {0,3}\|.*")

(defn split
  "Lines of `text` as the pod numbers them, each keeping its trailing \\r:
   the empty line a trailing newline would add is dropped, and `\"\"` has no
   lines."
  [text]
  (let [raw (str/split text #"\n" -1)
        raw (if (str/ends-with? text "\n") (vec (butlast raw)) (vec raw))]
    (if (= text "") [] raw)))

(defn strip-cr
  "The line without its trailing \\r."
  [line]
  (if (str/ends-with? line "\r") (subs line 0 (dec (count line))) line))

(defn leading-spaces
  "Number of leading spaces of `line`." [line]
  (count (take-while #(= \space %) line)))

(defn block-text
  "Lines of a block joined with \\n (without \\r), as used for opaque blobs."
  [block]
  (str/join "\n" (map strip-cr (:lines block))))

(defn fence-open
  "{:char \\` :n 3 :info \"lang\"} of a fence line of the profile, else nil."
  [line]
  (when-let [[_ bfence binfo tfence tinfo] (re-matches re-fence (strip-cr line))]
    (let [fence (or bfence tfence) info (if bfence binfo tinfo)]
      {:char (first fence) :n (count fence) :info (str/trim info)})))

(defn fence-close?
  "True when `line` closes a fence of character `ch` opened with `n` of them."
  [line ch n]
  (boolean (re-matches (re-pattern (str "^ {0,3}" (if (= ch \`) "`" "~") "{" n ",} *$"))
                       (strip-cr line))))

(defn list-marker
  "{:indent i :marker \"-\" :ordered? false :number nil :width 2} for a line
   carrying a list marker of the profile (`-`, `*`, `+`, `N.`), else nil."
  [line]
  (when-let [[_ indent marker] (re-matches re-list (strip-cr line))]
    (let [ordered? (boolean (re-matches #"\d.*" marker))]
      {:indent (count indent) :marker marker :ordered? ordered?
       :number (when ordered? (parse-long (subs marker 0 (dec (count marker)))))
       :width (inc (count marker))})))

(defn marker-type
  "Marker family of a list line: :ordered or the bullet character string."
  [line]
  (when-let [m (list-marker line)] (if (:ordered? m) :ordered (:marker m))))

(defn classify
  "The profile's kind of a single line (docs/v2/04 §3.1): what block the line
   would start if it started one — :blank, :code (a fence), :heading,
   :thematic-break, :quote, :list, :html, :table or :paragraph."
  [line]
  (let [l (strip-cr line)]
    (cond
      (re-matches re-blank l)   :blank
      (re-matches re-fence l)   :code
      (re-matches re-heading l) :heading
      (re-matches re-break l)   :thematic-break
      (re-matches re-quote l)   :quote
      (re-matches re-list l)    :list
      (re-matches re-html l)    :html
      (re-matches re-table l)   :table
      :else                     :paragraph)))
