(ns kimun.markdown.cst-ast
  "SLDB-MD as a view over the tree-sitter CST (docs/v2/14 §13 etapa S.2,
   decision 29, and decision 13 of 2026-12-01: tree-sitter wherever it can).
   This is the only reader of Markdown blocks: the pod's **block** CST
   (`parse-block`, no inline) is segmented into profile blocks and the
   closed-profile rules of `kimun.lib.markdown.profile` are applied *after*
   the parse — `_` never emphasis, out-of-profile → `:opaque` byte for byte.
   The content of a quote or a list item is read by the pod too.

   What the pod decides: where every fenced code block opens and closes (the
   pod pairs the fences), whether line 0 opens a metadata block, and the
   extent and kind of every block the profile reads the same way. Some CST
   nodes are rebuilt from their own structure: a setext heading is its
   paragraph plus its underline (the profile has no setext headings: a `---`
   underline is a thematic break, a `===` one is paragraph text) and a block
   quote ends at its last `>` line (the lazy lines after it are a paragraph
   of their own). Where the closed profile reads lines differently from
   CommonMark (`1)` lists, consecutive link-reference definitions, lazy
   continuation into a list, a `<span>` or `|` line inside a paragraph, list
   items aligned to the first marker's width) the profile's per-line rules
   (`kimun.lib.markdown.lines`, docs/v2/04 §3.1) set the extent of the block
   that starts on that line; they never open a fence the pod did not. When
   such a block ends inside a pod node, or past an error the pod recovered
   from, the pod reads the rest of the text again on its own (`segment-lines`).

   The canonical render stays a function of the neutral AST
   (`kimun.lib.markdown.render`), so the round trip is preserved. Without the
   pod there is no Markdown reading: `:markdown/parser-unavailable`."
  (:require [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.ports.interface.treesitter :as ts]
            [kimun.markdown.lines :as md-lines]
            [kimun.markdown.profile :as profile]))

(declare pod-root)

(defn- expand
  "Top-level named block nodes of a block CST root, `section` wrappers flattened
   (the flattening the pod's `blocks` var also does), and so are the ERROR
   wrappers of the pod's error recovery: the blocks it recovered are inside."
  [node]
  (mapcat (fn [c]
            (cond
              (not (:named c)) []
              (contains? #{"section" "ERROR"} (:type c)) (expand c)
              :else [c]))
          (:children node)))

(defn- kind
  "SLDB-MD kind of a pod block type, or nil when the type has no direct
   counterpart. Indented code and link-reference definitions are out of the
   profile (docs/v2/04 §3.1, §11) and read as paragraph text; setext headings
   are rebuilt apart (`node-blocks`)."
  [t]
  (case t
    ("minus_metadata" "plus_metadata") :frontmatter
    "atx_heading" :heading
    "link_reference_definition" :paragraph
    "paragraph" :paragraph
    "fenced_code_block" :code
    "block_quote" :quote
    "list" :list
    "thematic_break" :thematic-break
    "html_block" :html
    "pipe_table" :table
    nil))

(defn- line-spans
  "Line spans `[start end)` of the pod nodes. `ts/block-span` is the rule of R2; it needs
   one correction: when a node ends mid-line (end column > 0) and the next node
   starts on that same line, the line belongs to the next node, so the current
   one ends before it (the pod splits a line between two nodes)."
  [nodes]
  (let [spans (mapv ts/block-span nodes)
        starts (mapv #(first (:start_point %)) nodes)]
    (mapv (fn [k [s e]]
            (let [[er ec] (:end_point (nth nodes k))
                  next-sr (get starts (inc k))]
              (if (and (pos? ec) (= next-sr er) (= e (inc er)))
                [s er]
                [s e])))
          (range) spans)))

(defn- line-kind
  "The profile kind of line `i` (`kimun.lib.markdown.lines/classify`), with the pod's word on
   fences: a line where the pod opens a fenced code block (`fences`, start
   line → end line) is :code whatever it looks like."
  [lines fences i]
  (if (contains? fences i) :code (md-lines/classify (nth lines i))))

(defn- same-list-marker? [w mt line]
  (let [m (md-lines/list-marker line)]
    (and m (< (:indent m) w) (= (md-lines/marker-type line) mt))))

(defn- continues-block?
  "The profile's continuation rule (docs/v2/04 §3.1): does `line`, of profile
   kind `k`, belong to the open block `b`? For lists the next line is the
   lookahead over blank lines."
  [b line k next-line]
  (case (:kind b)
    :quote (= k :quote)
    (:html :table) (not= k :blank)
    :paragraph (= k :paragraph)
    :list (let [w (:width b) mt (:marker-type b)]
            (or (same-list-marker? w mt line)
                (and (= k :blank) next-line
                     (or (same-list-marker? w mt next-line)
                         (>= (md-lines/leading-spaces next-line) w)))
                (and (not= k :blank) (>= (md-lines/leading-spaces line) w))
                (= k :paragraph)))
    false))

(defn- profile-block-at
  "The block that starts at non-blank line `i` by the profile's per-line
   rules, as `[block end-line]`. A code block that starts here is always the
   pod's (`fences`), and a fence-looking line the pod does not open starts
   paragraph text. A block that continues over a line where the pod opens a
   fence (a list item aligned to the first marker's width) takes it: then the
   pod reads the rest again (`segment-lines`)."
  [lines fences i]
  (let [n (count lines)
        line0 (nth lines i)
        k0 (line-kind lines fences i)
        k0 (if (and (= k0 :code) (not (contains? fences i))) :paragraph k0)]
    (cond
      (= k0 :code)
      (let [end (get fences i)]
        [{:kind :code :lines (subvec lines i end)} end])

      (contains? #{:heading :thematic-break} k0)
      [{:kind k0 :lines [line0]} (inc i)]

      :else
      (let [b0 (cond-> {:kind k0 :lines [line0]}
                 (= k0 :list) (assoc :width (:width (md-lines/list-marker line0))
                                     :marker-type (md-lines/marker-type line0)))]
        (loop [j (inc i) b b0]
          (if (>= j n)
            [b j]
            (let [line (nth lines j)]
              (if (continues-block? b line (line-kind lines fences j) (when (< (inc j) n) (nth lines (inc j))))
                (recur (inc j) (update b :lines conj line))
                [b j]))))))))

(defn- next-non-blank [lines i]
  (loop [k i]
    (if (and (< k (count lines)) (= :blank (md-lines/classify (nth lines k))))
      (recur (inc k))
      k)))

(defn- trim-end-blanks
  "Drops trailing blank lines absorbed by a pod block, except in code/frontmatter."
  [lines i j k]
  (if (contains? #{:code :frontmatter} k)
    j
    (loop [e j]
      (if (and (> e i) (= :blank (md-lines/classify (nth lines (dec e)))))
        (recur (dec e))
        e))))

(defn- paren-list?
  "True when the CST list `node` uses `)` markers, which the profile does not have."
  [node]
  (some #(= "list_marker_parenthesis" (:type (first (:children %)))) (:children node)))

(defn- node-blocks
  "Profile blocks the CST node `node` spanning `[i j)` gives by its own
   structure, as `[[block ...] end-line]`, or nil when the profile reads
   those lines another way (`prof` is the `[block end]` of `profile-block-at`).
   - setext heading: its paragraph, and its underline as a thematic break
     (`---`) or as one more line of the paragraph (`===`);
   - block quote: it ends at its last `>` line (lazy lines are not quoted);
   - a list with `)` markers: nil (the profile has no such lists);
   - any other node: adopted when the profile gives the line where it
     starts the same kind and ends it on the same line."
  [lines fences node i j [prof-b prof-end]]
  (let [t (:type node)
        k (kind t)
        j (trim-end-blanks lines i j k)
        paragraph? #(= :paragraph (line-kind lines fences %))]
    (case t
      "setext_heading"
      (let [u (some #(when (str/starts-with? (:type %) "setext_h") (first (:start_point %))) (:children node))]
        (when (and u (= j (inc u)) (every? paragraph? (range i u)))
          (case (line-kind lines fences u)
            :thematic-break [[{:kind :paragraph :lines (subvec lines i u)}
                              {:kind :thematic-break :lines [(nth lines u)]}] (inc u)]
            :paragraph (when (= prof-end (inc u))
                         [[{:kind :paragraph :lines (subvec lines i (inc u))}] (inc u)])
            nil)))

      "block_quote"
      (let [q (or (first (remove #(= :quote (line-kind lines fences %)) (range i j))) j)]
        (when (and (> q i) (= q prof-end))
          [[{:kind :quote :lines (subvec lines i q)}] q]))

      (when (and k (> j i) (= j prof-end) (= k (:kind prof-b))
                 (not (and (= t "list") (paren-list? node))))
        [[{:kind k :lines (subvec lines i j)}] j]))))

(defn- error-node?
  "True for an ERROR node or a subtree the pod marks as holding one: its
   extent is the pod's error recovery, not a block."
  [node]
  (or (= "ERROR" (:type node)) (:error node) (:has_error node)))

(defn- top-level-fence?
  "True when `node` is a fenced code block that opens a top-level block of
   `lines`: only spaces precede it on its line, at most three. A fence that
   the pod's error recovery hoists out of a container (after a `>`, or at
   column 4 or past it) belongs to that container."
  [lines node]
  (let [[row col] (:start_point node)]
    (and (= "fenced_code_block" (:type node))
         (<= col 3)
         (< row (count lines))
         (str/blank? (subs (nth lines row) 0 (min col (count (nth lines row))))))))

(defn- walk
  "Profile blocks of `lines` from the pod's top-level `nodes`, as `{:blocks
   [...] :rest r}`: the non-blank blocks with their `:start`, in order, up to
   line `r` when the profile ended a block strictly inside a pod node, or
   past the start of an error node of the pod (the pod's reading of what
   follows is then out of context or error recovery, see `segment-lines`),
   else `:rest` nil. `fm?` allows frontmatter on line 0."
  [lines nodes fm?]
  (let [spans (line-spans nodes)
        n-lines (count lines)
        n-nodes (count nodes)
        fences (into {} (keep (fn [[node [s e]]]
                                (when (top-level-fence? lines node) [s e]))
                              (map vector nodes spans)))
        node-ends (mapv (fn [node [s e]] (trim-end-blanks lines s e (kind (:type node)))) nodes spans)
        inside-a-node? (fn [end] (some (fn [[[s _] e]] (and (< s end) (< end e))) (map vector spans node-ends)))
        first-error (first (keep (fn [[node [s _]]] (when (error-node? node) s)) (map vector nodes spans)))
        fm-end (when (and fm? (pos? n-nodes)
                          (contains? #{"minus_metadata" "plus_metadata"} (:type (first nodes)))
                          (zero? (ffirst spans)))
                 (profile/frontmatter-end lines))]
    (loop [cur (next-non-blank lines 0)
           idx 0
           acc []]
      (if (>= cur n-lines)
        {:blocks acc :rest nil}
        (let [idx (loop [m idx]
                    (if (and (< m n-nodes) (< (first (nth spans m)) cur))
                      (recur (inc m))
                      m))]
          (if (and (zero? cur) fm-end)
            (let [end (inc fm-end)]
              (recur (next-non-blank lines end) idx
                     (conj acc {:kind :frontmatter :lines (subvec lines 0 end) :start 0})))
            (let [prof (profile-block-at lines fences cur)
                  [i j] (when (< idx n-nodes) (nth spans idx))
                  node (when (< idx n-nodes) (nth nodes idx))
                  adopted (when (and (= i cur) (not (error-node? node)))
                            (node-blocks lines fences node i j prof))
                  [bs end] (or adopted [[(dissoc (first prof) :width :marker-type)] (second prof)])
                  starts (reductions + cur (map #(count (:lines %)) bs))
                  acc (into acc (map #(assoc %1 :start %2) bs starts))
                  nxt (next-non-blank lines end)]
              (if (and (< nxt n-lines) (or (inside-a-node? end) (and first-error (< first-error nxt))))
                {:blocks acc :rest nxt}
                (recur nxt idx acc)))))))))

(defn- segment-lines
  "Profile blocks of `lines` (non-blank, with `:start`), read from the pod's
   top-level `nodes`. Where the profile ends a block inside a pod node (a
   list that takes a line the pod read as outside it, a quote that ends at
   its last `>` line), or past an error the pod recovered from, the pod reads
   the rest of the text again on its own, so every block is the pod's
   reading of the text it starts. `fm?` allows frontmatter on line 0."
  [lines nodes fm?]
  (loop [off 0 nodes nodes fm? fm? acc []]
    (let [{:keys [blocks rest]} (walk (subvec lines off) nodes fm?)
          acc (into acc (map #(update % :start + off) blocks))]
      (if rest
        (let [off' (+ off rest)]
          (recur off' (vec (expand (pod-root (str/join "\n" (subvec lines off'))))) false acc))
        acc))))

(defn- pod-root
  "The pod's block CST root of `s`; `:markdown/parser-unavailable` without
   the pod."
  [s]
  (when-not (ts/available?)
    (err/raise :markdown/parser-unavailable
               (ts/missing-pod-message)
               (ts/unavailable-data)))
  (first (ts/parse-block (ts/with-final-newline s))))

(defn- with-blanks
  "Lossless block list: the non-blank `bs` plus one `:blank` block for each
   run of lines between them."
  [lines bs]
  (loop [cur 0 bs bs out []]
    (if-let [b (first bs)]
      (let [s (:start b)
            out (cond-> out (< cur s) (conj {:kind :blank :lines (subvec lines cur s) :start cur}))]
        (recur (+ s (count (:lines b))) (rest bs) (conj out b)))
      (cond-> out (< cur (count lines)) (conj {:kind :blank :lines (subvec lines cur) :start cur})))))

(defn segment
  "Markdown text → its profile blocks `{:blocks [{:kind :lines :start} ...]
   :trailing-newline? bool}`, lossless: the `:lines` of the blocks (`:blank`
   runs included) concatenate back to `s` (`text`), each line keeping its
   trailing \\r. Option `:frontmatter?` (default true) lets line 0 open a
   frontmatter block (docs/v2/07 §5); the content of a quote or a list item
   has none. Raises `:markdown/parser-unavailable` without the pod."
  ([s] (segment s {}))
  ([s {:keys [frontmatter?] :or {frontmatter? true}}]
   (let [ls (md-lines/split s)
         bs (if (empty? ls) [] (segment-lines ls (vec (expand (pod-root s))) frontmatter?))]
     {:blocks (with-blanks ls bs) :trailing-newline? (str/ends-with? s "\n")})))

(defn text
  "Reconstructs the original text from the output of `segment`."
  [{:keys [blocks trailing-newline?]}]
  (str (str/join "\n" (mapcat :lines blocks)) (when trailing-newline? "\n")))

(defn- non-blank [seg] {:blocks (filterv #(not= :blank (:kind %)) (:blocks seg))})

(defn- inner-segment
  "`segment` of the content of a quote or a list item: no frontmatter."
  [s]
  (non-blank (segment s {:frontmatter? false})))

(defn parse
  "Markdown text → neutral AST `{:type :document :attrs {} :children [...]}`,
   segmented by the tree-sitter pod and converted with the SLDB-MD profile
   rules. Raises `:markdown/parser-unavailable` without the pod."
  [host s]
  {:type :document :attrs {}
   :children (profile/from-blocks host inner-segment (non-blank (segment s)))})
