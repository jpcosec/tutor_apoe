(ns kimun.markdown.profile
  "Profile blocks → neutral structural AST of SLDB-MD (docs/v2/04 §3.2, §4,
   §7), and the profile's frontmatter rule (docs/v2/07 §5). Total: anything
   outside the profile becomes an :opaque block. The blocks come from the
   tree-sitter pod (`kimun.lib.markdown.cst-ast`), which also segments the
   content of quotes and list items: `from-blocks` takes that segmenter as
   an argument, so these rules never read Markdown on their own."
  (:require [clojure.string :as str]
            [kimun.markdown.inline :as inline]
            [kimun.markdown.lines :as md-lines]))

(declare blocks)

(defn- opaque [format blob] {:type :opaque :format format :blob blob})

(defn- heading-block [host b]
  (let [line (md-lines/strip-cr (first (:lines b)))
        [_ hashes rest] (re-matches #"^ {0,3}(#{1,6})(?: (.*)|)$" line)
        rest (-> (or rest "") (str/replace #"(?<!\\)\s+#+\s*$" "") (str/replace #"^#+$" "") str/trim)
        r (inline/parse host rest)]
    (if (= :unparsed r)
      (opaque "markdown/unparsed" (md-lines/block-text b))
      {:type :heading :attrs {:level (count hashes) :marks (:marks r)} :text (:text r)})))

(defn- paragraph-block [host b]
  (let [logical (str/join " " (map (comp str/trim md-lines/strip-cr) (:lines b)))
        r (inline/parse host logical)]
    (if (= :unparsed r)
      (opaque "markdown/unparsed" (md-lines/block-text b))
      {:type :paragraph :attrs {:marks (:marks r)} :text (:text r)})))

(defn- code-block
  "A fenced code block. The pod decides where the fence opens and closes; the
   info string is everything after the opening fence, trimmed."
  [b]
  (let [first-line (md-lines/strip-cr (first (:lines b)))
        [_ fence info] (re-matches #"^ {0,3}(`{3,}|~{3,})(.*)$" first-line)
        ch (first fence) n (count fence)
        body (rest (:lines b))
        closed? (and fence (seq body) (md-lines/fence-close? (last body) ch n))
        content (if closed? (butlast body) body)
        info (str/trim (or info ""))]
    {:type :code
     :attrs (if (str/blank? info) {} {:lang info})
     :text (str/join "\n" (map md-lines/strip-cr content))}))

(defn- quote-block [host segment b]
  (let [inner (str/join "\n" (map #(str/replace (md-lines/strip-cr %) #"^ {0,3}> ?" "") (:lines b)))]
    {:type :quote :attrs {} :children (blocks host segment (segment inner))}))

(defn- dedent [line w]
  (let [k (min w (count (take-while #(= \space %) line)))] (subs line k)))

(defn- list-block [host segment b]
  (let [ls (mapv md-lines/strip-cr (:lines b))
        first-m (md-lines/list-marker (first ls))
        w (:width first-m)
        marker-type (fn [m] (if (:ordered? m) :ordered (:marker m)))
        ;; split into items at lines carrying a marker of the same type at indent < w
        items (reduce (fn [items line]
                        (let [m (md-lines/list-marker line)]
                          ;; the first line always opens an item: an indented block's
                          ;; own width leaves indent >= w (a crash before this guard)
                          (if (and m (or (empty? items) (< (:indent m) w)))
                            (conj items {:marker m :lines [line]})
                            (update items (dec (count items)) update :lines conj line))))
                      [] ls)
        mixed? (some #(not= (marker-type (:marker %)) (marker-type first-m)) items)
        item-ast (fn [{:keys [marker lines]}]
                   (let [first-line (str (apply str (repeat w \space))
                                         (subs (first lines) (+ (:indent marker) (:width marker))))
                         inner (str/join "\n" (map #(dedent % w) (cons first-line (rest lines))))
                         kids (blocks host segment (segment inner))]
                     (when (and (seq kids) (contains? #{:paragraph :heading :code :opaque} (:type (first kids))))
                       {:type :item :attrs {} :children kids})))
        asts (map item-ast items)]
    (if (or mixed? (some nil? asts))
      (opaque "markdown/unparsed" (str/join "\n" ls))
      {:type :list
       :attrs (if (:ordered? first-m) {:ordered true :start (:number first-m)} {:ordered false})
       :children (vec asts)})))

(defn- block [host segment b]
  (case (:kind b)
    :blank          nil
    :heading        (heading-block host b)
    :paragraph      (paragraph-block host b)
    :code           (code-block b)
    :thematic-break {:type :thematic-break :attrs {}}
    :quote          (quote-block host segment b)
    :list           (list-block host segment b)
    :frontmatter    (opaque "markdown/frontmatter" (md-lines/block-text b))
    :html           (opaque "markdown/html" (md-lines/block-text b))
    :table          (opaque "markdown/table" (md-lines/block-text b))))

(defn- blocks [host segment cst]
  (vec (keep #(block host segment %) (:blocks cst))))

(defn from-blocks
  "Neutral AST children of a profile block list `{:blocks [...]}` (docs/v2/04
   §3.2, §4). `segment` maps the text inside a quote or a list item to its own
   `{:blocks [...]}`; the pod view (`kimun.lib.markdown.cst-ast`) passes
   itself."
  [host segment cst]
  (blocks host segment cst))

;; --- frontmatter (docs/v2/07 §5) ---

(def ^:private re-yaml-start
  #"^(?:[A-Za-z0-9_\"'][A-Za-z0-9_.\"'-]*[ \t]*:.*|#[ \t].*)")

(def ^:private re-yaml-key-or-item
  #"^(?:[A-Za-z0-9_\"'][A-Za-z0-9_.\"'-]*[ \t]*:.*|-[ \t]+.*|-$)")

(def ^:private re-block-scalar-open
  #"^( *)(?:-[ \t]+|[^:#][^:]*:[ \t]*)[|>][+-]?\d*[ \t]*(?:#.*)?$")

(def ^:private re-atx-heading
  #"^#{1,6} .+")

(defn- yaml-comment-before-entry?
  "True when `# ...` at index `idx` (below `end`) is followed by another `# `
   comment or a YAML key/list-item line before any blank line or closing fence."
  [ls idx end]
  (loop [j (inc idx)]
    (when (< j end)
      (let [l (md-lines/strip-cr (nth ls j))]
        (cond
          (re-matches #"^#[ \t].*" l) (recur (inc j))
          (re-matches re-yaml-key-or-item l) true
          :else false)))))

(defn- multiline-yaml-frontmatter?
  "True when lines `1..(dec end)` look like multiline YAML rather than Markdown
   prose separated by thematic breaks: line 1 starts with a YAML key or `# `
   comment, and no unindented ATX heading appears outside indented YAML block
   scalars (`|`/`>`)."
  [ls end]
  (let [l1 (md-lines/strip-cr (nth ls 1))]
    (when (re-matches re-yaml-start l1)
      (loop [i 1 scalar-indent nil]
        (if (>= i end)
          true
          (let [l (md-lines/strip-cr (nth ls i))
                ws (md-lines/leading-spaces l)
                in-scalar? (and (some? scalar-indent)
                                (or (str/blank? l) (> ws scalar-indent)))]
            (cond
              in-scalar?
              (recur (inc i) scalar-indent)

              (str/blank? l)
              (recur (inc i) nil)

              (re-matches re-atx-heading l)
              (if (and (re-matches #"^# .+" l)
                       (yaml-comment-before-entry? ls i end))
                (recur (inc i) nil)
                false)

              :else
              (let [next-scalar (when-let [[_ indent] (re-matches re-block-scalar-open l)]
                                  (count indent))]
                (recur (inc i) next-scalar)))))))))

(defn frontmatter-end
  "Index of the line closing a frontmatter block that opens on line 0 of
   `ls`, or nil: `---`, then YAML lines (without blank lines, or multiline
   YAML starting with a YAML key / `# comment` and containing no unindented
   ATX headings outside indented `|`/`>` block scalars), then `---`. The pod
   proposes the block (`minus_metadata`); this rule of the profile says
   whether it is YAML frontmatter or prose between thematic breaks."
  [ls]
  (when (and (>= (count ls) 3) (re-matches #"---[ \t]*" (md-lines/strip-cr (first ls))))
    (when-let [end (loop [i 1]
                     (when (< i (count ls))
                       (if (re-matches #"---[ \t]*" (md-lines/strip-cr (nth ls i)))
                         (when (> i 1) i)
                         (recur (inc i)))))]
      (let [has-blank? (some #(str/blank? (md-lines/strip-cr %)) (subvec (vec ls) 1 end))]
        (when (or (not has-blank?)
                  (multiline-yaml-frontmatter? ls end))
          end)))))
