(ns kimun.markdown.anchors
  "Structural anchors of a Markdown document as EVIDENCE, with no identity (S2a of the
   parser plan, docs/v2/12 §1 S2, docs/v2/14 §13): a locator inside the
   document plus the reading contract it was computed under, and a hash of what
   is there. Nothing here mints an id, writes a store or touches a cache: it is
   a pure function over the neutral AST (`kimun.lib.markdown.ast/parse`),
   which both parsers share (docs/v2/21, rule 6: the anchoring is a locator and
   a contract; the identity of a unit comes from `K1e` when it is marked).

   - A SECTION is a heading and everything up to the next heading of the same
     or a higher level; sections nest by level. What comes before the first
     heading (frontmatter included) belongs to the root section (empty path).
   - A BLOCK is each direct child of the document (`:heading :paragraph :list
     :code :quote :opaque`). This reader anchors blocks, not their insides;
     how deep a model goes (re-parsing a block with its own grammar) is
     declared per model (docs/v2/04 §7.1).
   - A section locator is its path of titles with the ordinal among sisters
     that share the title: `[{:title \"A\" :n 0} {:title \"B\" :n 0}]`.
   - A block locator is `{:section <path> :type <type> :n <ordinal among the
     direct-content blocks of that type in that section>}`; the heading of a
     section is the block `{:section <its own path> :type :heading :n 0}`.
   - Ordinals SHIFT when something is inserted: a locator is stable evidence of
     where a block was read, never an identity.
   - The hash is `canon/digest` of the sub-AST (the block, or the vector of the
     section's blocks with its heading and its subsections).

   Line/byte ranges are not in the neutral AST: they are taken from an
   already-aligned list of line spans (`:spans`, one per top-level AST child,
   in order) that the caller gets from the block layer
   (`kimun.lib.markdown.blocks/parse`) after checking it matches the AST one
   to one (`aligned-spans`). Without aligned spans the result simply carries no
   ranges. The reading
   contract is likewise supplied by the caller (`:parse-contract`): it is not
   computed here, so nothing about the environment is assumed.

   The state of a mark is the generic table of `kimun.kernel.anchoring.marks`, read
   here through the Markdown lookups (`lookup`, `mark-states`, `advance-marks`).
   `language` is Markdown as a `kimun.kernel.trees.language` map, registered from
   `kimun.lib.languages`: the forms of its inner locators (`read-locator`) are the
   ones `kimun.kernel.anchoring.declared` documents."
  (:require [clojure.string :as str]
            [kimun.ports.interface.default :as host-default]
            [kimun.base.interface.canon :as canon]
            [kimun.ports.interface.core :as ports]
            [kimun.trees.interface.language :as language]
            [kimun.anchoring.interface.marks :as mark-table]
            [kimun.markdown.ast :as ast]
            [kimun.markdown.blocks :as blocks]))

(defn- heading? [b] (= :heading (:type b)))
(defn- level-of [b] (or (get-in b [:attrs :level]) 0))

(defn- title-of
  "The heading's text as it is (the AST already holds the inline text)."
  [b]
  (or (:text b) ""))

(defn- offsets
  "Byte offset of the start of each line of `text` (0-based), so a line span
   becomes a byte span."
  [^String text]
  (let [n (count text)]
    (loop [i 0 acc [0]]
      (if (>= i n)
        acc
        (recur (inc i) (if (= \newline (.charAt text i)) (conj acc (inc i)) acc))))))

(defn- byte-span
  "`[start end)` bytes of lines `[ls le)` of `text`, or nil when the text has
   fewer lines that that."
  [starts text [ls le]]
  (let [n (count starts)]
    (when (and (<= 0 ls) (<= ls le) (<= le n))
      [(nth starts ls)
       (if (< le n) (nth starts le) (count text))])))

(defn- section-tree
  "Walks the top-level `blocks` and returns
   `{:sections [{:locator :level :from :to}] :block-sections [path …]}`: the
   sections in document order with the index range of their blocks (heading
   included) and, per block index, the path of the section that holds it. The
   root section (path `[]`) is implicit and not listed."
  [blocks]
  (let [n (count blocks)
        root {:path [] :level 0 :counts {} :from 0}
        emit (fn [top to] {:locator (:path top) :level (:level top) :from (:from top) :to to})]
    (loop [i 0
           stack [root]
           sections []
           block-sections []]
      (if (>= i n)
        {:sections (vec (sort-by :from
                                 (concat sections (map #(emit % n) (rest stack)))))
         :block-sections (vec block-sections)}
        (let [b (nth blocks i)]
          (if (heading? b)
            (let [lvl (level-of b)
                  [closed stack] (loop [stack stack closed []]
                                   (if-let [top (peek stack)]
                                     (if (>= (:level top) lvl)
                                       (recur (pop stack) (conj closed (emit top i)))
                                       [closed stack])
                                     [closed stack]))
                  parent (peek stack)
                  t (title-of b)
                  sib (get (:counts parent) t 0)
                  path (conj (:path parent) {:title t :n sib})
                  parent (update-in parent [:counts t] (fnil inc 0))
                  stack (conj (pop stack) parent)]
              (recur (inc i)
                     (conj stack {:path path :level lvl :from i :counts {}})
                     (into sections closed)
                     (conj (vec block-sections) path)))
            (recur (inc i) stack sections
                   (conj (vec block-sections) (:path (peek stack))))))))))

(defn- block-locators
  "The locator of every top-level block, from its section path and its ordinal
   among the blocks of the same type that are direct content of that section."
  [blocks block-sections]
  (let [seen (atom {})]
    (mapv (fn [b path]
            (let [k [path (:type b)]
                  n (get @seen k 0)]
              (swap! seen assoc k (inc n))
              {:section path :type (:type b) :n n}))
          blocks block-sections)))

(defn- text-leaves
  "The leaves of the document: the paragraphs and headings that have plain
   text, in document order, as `{:locator <block locator> :graphemes [g …]}`.
   The plain text is the `:text` of the neutral AST (inline markup removed,
   NFC), and graphemes are the kernel's (`ports/graphemes`), docs/v2/02 §4.1.
   Code, lists, quotes and opaque blocks (what is outside the SLDB-MD profile
   included) have no leaf: nothing is invented for them."
  [host blocks locators]
  (let [seg (ports/segmenter host)]
    (vec (for [[b loc] (map vector blocks locators)
               :when (and (#{:paragraph :heading} (:type b)) (seq (:text b)))]
           {:locator loc :graphemes (vec (ports/graphemes seg (:text b)))}))))

(defn aligned-spans
  "Line spans `[[start end) …]` of the top-level blocks of `text` when the block
   layer (`kimun.lib.markdown.blocks/parse`, the pod when it is there) matches
   the neutral AST one to one: same count, in order, and each slice parsed
   alone yields exactly one block with the digest of its AST child. Nil when
   that does not hold, so no range is invented from a misaligned layer. The
   one check of that alignment: `docs anchors` and the captures share it."
  [text]
  (let [children (:children (ast/parse host-default/host text))]
    (try
      (let [bs (blocks/parse text)
            spans (mapv :map bs)
            lines (vec (str/split-lines text))
            slice (fn [[ls le]] (str/join "\n" (subvec lines (long ls) (long (min le (count lines))))))]
        (when (and (every? some? spans) (= (count bs) (count children))
                   (every? true? (map (fn [blk b]
                                        (let [kids (:children (ast/parse host-default/host (slice (:map blk))))]
                                          (and (= 1 (count kids))
                                               (= (canon/digest host-default/host (first kids))
                                                  (canon/digest host-default/host b)))))
                                      bs children)))
          spans))
      (catch Exception _ nil))))

(defn anchors
  "Structural anchors of Markdown `text` under `host` (see the namespace
   docstring): `{:sections [{:locator :level :hash :lines :bytes :blocks}]
   :blocks [{:locator :hash :lines :bytes}] :parse-contract c}` in document
   order, plus the `:parse-contract` the caller supplied.

   `opts`:
   - `:spans` `[[start-line end-line) …]`, one per top-level AST child, in
     order: line ranges taken from an aligned block layer. When absent (or when
     its count does not match the AST) no `:lines`/`:bytes` are emitted.
   - `:parse-contract` the reading contract the caller recorded; copied as is.
   - `:leaves` when true, also `:leaves` (the plain text of each paragraph and
     heading, as graphemes of its NFC text, with the block locator) and a
     `:digest-fn`, what `span-anchor` and the marks of kind `:span` (S2b-r) need.
     Off by default: the result is then exactly what it always was.
   - `:nodes` when true, also `:nodes`, the neutral AST child of each block in
     the order of `:blocks` (what `block-content` reads the inner text of).

   Section hashes are the digest of their blocks (heading and subsections
   included); a block hash is the digest of the block. Neither is an identity."
  ([host text] (anchors host text {}))
  ([host text {:keys [spans parse-contract leaves nodes]}]
   (let [blocks (:children (ast/parse host text))
         {:keys [sections block-sections]} (section-tree blocks)
         locators (block-locators blocks block-sections)
         starts (offsets (str text))
         aligned? (and spans (= (count spans) (count blocks)))
         block-range (fn [i] (when aligned?
                               (let [[ls le] (nth spans i)
                                     b (byte-span starts text [ls le])]
                                 {:lines [ls le] :bytes b})))
         block-anchors (mapv (fn [b loc i]
                               (cond-> {:locator loc :hash (canon/digest host b)}
                                 (block-range i) (merge (block-range i))))
                             blocks locators (range))
         section-anchors (mapv (fn [{:keys [locator level from to]}]
                                 (let [bs (subvec blocks from to)
                                       range (when aligned? (block-range from))
                                       end (when aligned? (block-range (dec to)))]
                                   (cond-> {:locator locator :level level
                                            :hash (canon/digest host (vec bs))
                                            :blocks (count bs)}
                                     range (assoc :lines [(first (:lines range))
                                                          (second (:lines end))])
                                     range (assoc :bytes [(first (:bytes range))
                                                          (second (:bytes end))]))))
                               sections)]
     (cond-> {:sections section-anchors :blocks block-anchors}
       parse-contract (assoc :parse-contract parse-contract)
       nodes (assoc :nodes blocks)
       leaves (assoc :leaves (text-leaves host blocks locators)
                     :digest-fn (fn [v] (canon/digest host v)))))))

(defn span-locator?
  "True when `locator` names a text range inside a block (S2b-r): `{:block <block
   locator> :range [start end]}`."
  [locator]
  (and (map? locator) (contains? locator :block) (contains? locator :range)))

(defn span-anchor
  "The anchor of the span `locator` (`{:block L :range [start end)}`) in
   `anchors` read with `:leaves`: `{:locator :hash :text}`, the hash being the
   digest of the sub-text. The range counts GRAPHEMES of the NFC plain text of
   the block (docs/v2/02 §4.1, decision 32), not source characters: the inline
   markup is not in it. Otherwise a typed rejection `{:error kind :why …}`, never
   an adjustment: `:invalid-range` (not two integers, negative, or empty:
   `start < end` is required), `:no-leaves` (anchors read without `:leaves`),
   `:unresolved` (no such block), `:no-plain-text` (the block is code, a list, a
   quote, or opaque, so outside the profile too) and `:out-of-range` (the range
   ends past the text). A range cannot cut a grapheme here: it is already
   counted in them."
  [anchors locator]
  (let [{:keys [block range]} locator
        [s e] range
        leaf (some #(when (= block (:locator %)) %) (:leaves anchors))
        known (some #(when (= block (:locator %)) %) (:blocks anchors))]
    (cond
      (not (and (sequential? range) (= 2 (count range)) (integer? s) (integer? e) (<= 0 s) (< s e)))
      {:error :invalid-range :range range
       :why "a span range is [start end) of whole numbers with 0 <= start < end (an empty range is not a mark)"}
      (nil? (:digest-fn anchors)) {:error :no-leaves :why "the anchors were read without :leaves"}
      leaf (let [g (:graphemes leaf) n (count g)]
             (if (> e n)
               {:error :out-of-range :range range :length n
                :why (str "the range ends past the plain text of the block (" n " graphemes)")}
               (let [t (apply str (subvec g s e))]
                 {:locator locator :hash ((:digest-fn anchors) t) :text t})))
      known {:error :no-plain-text :block block
             :why (str "a block of type `" (name (:type block)) "` has no plain text to mark a range in")}
      :else {:error :unresolved :block block :why "no block of this document has that locator"})))

(defn- span-twins
  "Every window of the plain text of the document with the length of `loc`'s
   range and the digest `h`, other than the range `a` resolves to, in document
   order, as `{:locator :hash}`. Windows may overlap. Used as CANDIDATES only."
  [anchors loc a h]
  (let [[s e] (:range loc)
        len (when (and (integer? s) (integer? e)) (- e s))
        dig (:digest-fn anchors)]
    (if-not (and dig len (pos? len))
      []
      (vec (for [{bl :locator g :graphemes} (:leaves anchors)
                 i (range 0 (inc (- (count g) len)))
                 :let [l {:block bl :range [i (+ i len)]}]
                 :when (and (not= l (:locator a))
                            (= h (dig (apply str (subvec g i (+ i len))))))]
             {:locator l :hash h})))))

(defn resolve-anchor
  "The anchor (a section, a block or, when `field-anchors` were merged in, an
   item or a nested key) of `anchors` whose `:locator` equals `locator`, or nil. Exact equality: a locator is read under one contract and
   one state of the document, not resolved by approximation."
  [anchors locator]
  (if (span-locator? locator)
    (let [r (span-anchor anchors locator)] (when-not (:error r) r))
    (some #(when (= locator (:locator %)) %)
          (concat (:sections anchors) (:blocks anchors) (:items anchors) (:nested anchors)))))

;; ---------------------------------------------------------------- structural marks (K1e)

(defn- entries-of
  "The anchors of `anchors` of `kind` (`:section`, `:block`, or, when
   `field-anchors` were merged in, `:item` and `:nested`)."
  [anchors kind]
  (case kind
    :section (:sections anchors)
    :block (:blocks anchors)
    :item (:items anchors)
    :nested (:nested anchors)))

(defn- anchor-at
  "The anchor of `kind` whose locator is `locator`, or nil."
  [anchors kind locator]
  (if (= :span kind)
    (let [r (span-anchor anchors locator)] (when-not (:error r) r))
    (first (filter #(= locator (:locator %)) (entries-of anchors kind)))))

(defn- same-hash
  "Anchors of `kind` other than `a` whose hash is `h`. An item or a nested key
   is only compared inside its own field (`loc`'s `:field`): the same value in
   another field is another thing."
  [anchors kind a h loc]
  (if (= :span kind)
    (span-twins anchors loc a h)
    (vec (remove #(identical? % a)
               (filter #(and (= h (:hash %))
                             (or (not (#{:item :nested} kind))
                                 (= (:field loc) (:field (:locator %)))))
                       (entries-of anchors kind))))))

(defn lookup
  "The lookups `kimun.kernel.anchoring.marks` reads a mark through, over the
   Markdown `anchors` (sections, blocks, spans when read with `:leaves`, and the
   items and nested keys of `field-anchors` when merged in)."
  [anchors]
  {:anchor-at (fn [kind locator] (anchor-at anchors kind locator))
   :same-hash (fn [kind a h locator] (same-hash anchors kind a h locator))})

(defn mark-states
  "`kimun.kernel.anchoring.marks/mark-states` of `marks` against the Markdown
   `anchors` of the text read now. A mark of kind `:span` (S2b-r; `anchors` read
   with `:leaves`) reads with the same table: its locator is `{:block L :range [s
   e)}`, its hash that of the sub-text, and the anchors with that hash are the other
   windows of that length in the plain text of ANY block of the document (not only
   its own: an ordinal shift would otherwise look like an edit in place)."
  [anchors marks]
  (mark-table/mark-states (lookup anchors) marks))

(defn advance-marks
  "`kimun.kernel.anchoring.marks/advance-marks` of `marks` against the Markdown
   `anchors` of the text written."
  [anchors marks]
  (mark-table/advance-marks (lookup anchors) marks))

;; ---------------------------------------------------------------- the language

(def ^:private block-types #{:heading :paragraph :list :code :quote :opaque})

(defn- path-element
  "`\"T\"` or `[\"T\" K]` as a section step `{:title :n}`, or nil."
  [e]
  (cond (string? e) {:title e :n 0}
        (and (vector? e) (= 2 (count e)) (string? (first e)) (pos-int? (second e)))
        {:title (first e) :n (dec (second e))}))

(defn- section-path
  "The section path of the vector `v` of titles, or nil when malformed."
  [v]
  (when (vector? v)
    (let [steps (mapv path-element v)]
      (when (every? some? steps) steps))))

(defn- block-part
  "`{:type T :n N}` → `[T (dec N)]`, or nil."
  [m]
  (when (and (map? m) (= #{:type :n} (set (keys m)))
             (block-types (:type m)) (pos-int? (:n m)))
    [(:type m) (dec (:n m))]))

(defn- range-part [r]
  (when (and (vector? r) (= 2 (count r)) (every? integer? r) (<= 0 (first r)) (< (first r) (second r)))
    r))

(defn read-locator
  "The inner `locator` of `(at path & locator)` declared at `at`, in its Markdown
   forms (see `kimun.kernel.anchoring.declared`), as `{:kind :section|:block|:span
   :locator l}` with `l` the locator `resolve-anchor` understands; raises
   `declare/bad-locator` when it is not one of them."
  [at path locator]
  (let [malformed (fn [why] (language/malformed at path locator why))
        [v blk rng & more] locator
        steps (section-path v)]
    (when more (malformed "at most a path, a block and a range"))
    (when-not steps (malformed "the first element is a vector of titles, each \"T\" or [\"T\" K] with K >= 1"))
    (if (nil? blk)
      (do (when (empty? steps) (malformed "the root section is not an anchor; name a block of it: [] {:type … :n …}"))
          {:kind :section :locator steps})
      (let [[t n] (or (block-part blk) (malformed "the block is {:type T :n N}, T one of heading paragraph list code quote opaque, N >= 1"))
            loc {:section steps :type t :n n}]
        (if (nil? rng)
          {:kind :block :locator loc}
          (let [r (or (range-part rng) (malformed "the range is [start end] of whole numbers with 0 <= start < end"))]
            {:kind :span :locator {:block loc :range r}}))))))

(defn- markdown-path? [path] (boolean (re-find #"(?i)\.(md|markdown)$" path)))

(defn- find-parts
  "The anchor `locator` names in `anchors` as a one-element vector (a span carries
   the `:lines` of its enclosing block), or an empty vector carrying `{:why s}` as
   metadata when a span does not resolve."
  [anchors locator]
  (if-let [r (resolve-anchor anchors locator)]
    [(cond-> r
       (and (nil? (:lines r)) (span-locator? locator))
       (assoc :lines (:lines (resolve-anchor anchors (:block locator)))))]
    (with-meta [] {:why (when (span-locator? locator)
                          (:why (span-anchor anchors locator)))})))

(defn- candidate-view
  "Projects a mark candidate `c` to `{:locator :reason}` plus `:lines` when
   present (looking up the enclosing block's `:lines` in `an` for `:span` candidates)."
  [an c]
  (let [loc (:locator c)
        lines (or (:lines c)
                  (when (span-locator? loc)
                    (:lines (resolve-anchor an (:block loc)))))]
    (cond-> (select-keys c [:locator :reason])
      lines (assoc :lines lines))))

(defn- states-of
  "The `mark-states` row of `target` (`{:kind :locator :hash}`, the hash read
   before) against the anchors read now, its candidates with their lines."
  [_before now-an target]
  (let [s (first (mark-states now-an {0 target}))]
    (assoc s :candidates (mapv #(candidate-view now-an %) (:candidates s)))))

(defn block-content
  "The inner text of the block `part` of `anchors` (read with `:nodes` and aligned
   spans) as `{:text s :line l}`, `l` the 0-based line of the document where `s`
   starts, or nil (a section, a span, a block of another type, or no line range):
   - a fenced code block: its body, without the fences (`l` the line after the
     opening fence);
   - the frontmatter (the `:opaque` block of format `markdown/frontmatter`, the
     first block of the root section, `[] {:type :opaque :n 1}`): the YAML
     between its `---` lines;
   - any other `:opaque` block (a pipe table, HTML, what is outside the
     profile): its text as it is."
  [anchors part]
  (let [i (first (keep-indexed #(when (= (:locator part) (:locator %2)) %1) (:blocks anchors)))
        node (when i (get (:nodes anchors) i))
        [ls] (:lines part)]
    (when (and node ls)
      (case (:type node)
        :code {:text (:text node) :line (inc ls)}
        :opaque (if (= "markdown/frontmatter" (:format node))
                  {:text (str/join "\n" (butlast (rest (str/split (:blob node) #"\n" -1)))) :line (inc ls)}
                  {:text (:blob node) :line ls})
        nil))))

(def language
  "Markdown (`.md`, `.markdown`) as a `kimun.kernel.trees.language` map: sections,
   blocks and spans of the SLDB-MD profile, read from the neutral AST with the
   aligned line spans and the leaves, candidates proposed by hash, and the inner
   text of code, frontmatter and opaque blocks (`block-content`) for `{:in id}`."
  {:id :markdown
   :accepts? markdown-path?
   :locator read-locator
   :parts (fn [host text] (anchors host text {:spans (aligned-spans text) :leaves true :nodes true}))
   :find find-parts
   :content block-content
   :states states-of
   :unsupported "an inner locator needs a Markdown file; other file types can only be anchored whole: (at \"path\")"})
