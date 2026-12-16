(ns kimun.declare.authoring
  "Ring 3 authoring & structural block adaptation service for Kimun: decomposes
   governed and source files (`.md`, `.markdown`, `.clj`, `.cljc`, `.cljs`,
   `.edn`, or text) into ordered editable blocks with Kimun locators, AST
   compaction metadata, anchors, and universal type bindings, and recomposes /
   atomically saves edited blocks back to disk."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kimun.analysis.interface.ast-compact :as ast-compact]
            [kimun.ports.interface.treesitter :as ts]
            [kimun.graph.interface.db :as db]
            [kimun.base.interface.err :as err]
            [kimun.clojure.interface :as clojure-anchors]
            [kimun.declare.declare :as declare]
            [kimun.projection.interface.write :as write-seen]
            [kimun.markdown.interface.cst-ast :as cst-ast]
            [kimun.markdown.interface.lines :as md-lines]))

(def ^:private protected-dirs #{".git" ".kimun"})

(defn classify-kind
  "Classifies project-relative path `rel-path` as \"markdown\", \"clojure\", or \"text\"."
  [rel-path]
  (let [p (str/lower-case (str rel-path))]
    (cond
      (or (str/ends-with? p ".md") (str/ends-with? p ".markdown")) "markdown"
      (or (str/ends-with? p ".clj")
          (str/ends-with? p ".cljc")
          (str/ends-with? p ".cljs")
          (str/ends-with? p ".edn")) "clojure"
      :else "text")))

(defn normalize-rel-path
  "Normalizes relative path `p` by replacing backslashes and trimming leading `./`."
  [p]
  (-> (str p)
      (str/replace "\\" "/")
      (str/replace #"^(\./)+" "")))

(defn safe-project-path
  "Confines `raw-path` inside canonical `root`. Rejects empty paths, `.`/`./`,
   absolute paths, Windows prefixes, `..` traversal, `.git`/`.kimun` segments,
   and symlinks escaping `root`. When `:must-exist?` is true, requires an
   existing regular file. Returns `{:abs fs-path :rel norm-rel :kind str}`."
  ([root raw-path] (safe-project-path root raw-path {:must-exist? true}))
  ([root raw-path {:keys [must-exist?] :or {must-exist? true}}]
   (when (or (not (string? raw-path))
             (str/blank? raw-path)
             (str/includes? raw-path "\u0000")
             (str/includes? raw-path "\\"))
     (err/raise :path/forbidden "invalid or forbidden relative path" {:path raw-path}))
   (let [trimmed (str/trim raw-path)
         _ (when (or (#{"" "." "./"} trimmed)
                     (str/starts-with? trimmed "/")
                     (str/starts-with? trimmed "~")
                     (re-find #"^[A-Za-z]:" trimmed))
             (err/raise :path/forbidden "path must stay relative to project root" {:path raw-path}))
         segs (remove #{"" "."} (str/split trimmed #"/+"))]
     (when (or (empty? segs)
               (some #{".."} segs)
               (some #(contains? protected-dirs (str/lower-case %)) segs))
       (err/raise :path/forbidden "path escapes project root or targets protected dir" {:path raw-path}))
     (let [real-root (fs/real-path (fs/absolutize root))
           rel (str/join "/" segs)
           candidate (fs/path real-root rel)
           root-prefix (str (str real-root) java.io.File/separator)
           inside? (fn [p]
                     (let [s (str p)]
                       (or (= s (str real-root))
                           (str/starts-with? s root-prefix))))]
       (loop [cur real-root [s & more] segs]
         (when s
           (let [nxt (fs/path cur s)]
             (when (fs/exists? nxt {:nofollow-links true})
               (let [real (try (fs/real-path nxt) (catch Exception _ nil))]
                 (when-not (and real (inside? real))
                   (err/raise :path/forbidden "symlink target leaves project root" {:path rel}))
                 (recur real more))))))
       (when (and must-exist? (fs/directory? candidate))
         (err/raise :path/forbidden "directory is not a readable file" {:path rel}))
       (when (and must-exist? (not (fs/regular-file? candidate)))
         (err/raise :file/not-found (str "file not found: " rel) {:path rel}))
       {:abs candidate
        :rel rel
        :kind (classify-kind rel)}))))

(defn- cst-kind->anchor-type
  "Maps Markdown CST block keyword `k` to Kimun declared anchor `:type` keyword."
  [k]
  (case k
    :heading :heading
    :paragraph :paragraph
    :list :list
    :code :code
    :quote :quote
    :opaque))

(defn- heading-title
  "Extracts clean heading level & title from ATX heading lines."
  [lines]
  (let [raw (md-lines/strip-cr (or (first lines) ""))
        [_ hashes rest-s] (re-matches #"^ {0,3}(#{1,6})(?: (.*)|)$" raw)]
    {:level (count (or hashes "#"))
     :title (-> (or rest-s "")
                (str/replace #"(?<!\\)\s+#+\s*$" "")
                (str/replace #"^#+$" "")
                str/trim)}))

(defn- markdown-blocks
  "Segments Markdown `text` into ordered editable blocks with Kimun locators and
   0-based half-open `:lines [start end]`."
  [text]
  (let [norm (str/replace (str text) "\r\n" "\n")
        {:keys [blocks]} (cst-ast/segment norm)
        non-blank (vec (remove #(= :blank (:kind %)) blocks))
        ;; Pre-count sister headings per parent path so duplicates use [\"Title\" K].
        sister-totals
        (:totals
         (reduce (fn [{:keys [stack totals]} b]
                   (if (= :heading (:kind b))
                     (let [{:keys [level title]} (heading-title (:lines b))
                           stack' (vec (take-while #(< (:level %) level) stack))
                           parent-titles (mapv :title stack')]
                       {:stack (conj stack' {:level level :title title})
                        :totals (update totals [parent-titles title] (fnil inc 0))})
                     {:stack stack :totals totals}))
                 {:stack [] :totals {}}
                 non-blank))]
    (:out
     (reduce (fn [{:keys [idx stack seen-headings occs out]} {:keys [kind lines start] :as b}]
               (let [end (+ start (count lines))
                     content (md-lines/block-text b)]
                 (cond
                   (= :frontmatter kind)
                   {:idx (inc idx)
                    :stack stack
                    :seen-headings seen-headings
                    :occs occs
                    :out (conj out {:id (str "b-" idx)
                                    :index idx
                                    :kind "frontmatter"
                                    :title "Frontmatter YAML"
                                    :locator []
                                    :lines [start end]
                                    :content content})}

                   (= :heading kind)
                   (let [{:keys [level title]} (heading-title lines)
                         stack' (vec (take-while #(< (:level %) level) stack))
                         parent-titles (mapv :title stack')
                         k-idx (inc (get seen-headings [parent-titles title] 0))
                         seen' (assoc seen-headings [parent-titles title] k-idx)
                         total-k (get sister-totals [parent-titles title] 1)
                         step (if (> total-k 1) [title k-idx] title)
                         new-stack (conj stack' {:level level :title title :step step})
                         sec-path (mapv :step new-stack)]
                     {:idx (inc idx)
                      :stack new-stack
                      :seen-headings seen'
                      :occs occs
                      :out (conj out {:id (str "b-" idx)
                                      :index idx
                                      :kind "heading"
                                      :level level
                                      :title (if (str/blank? title) "(Sección)" title)
                                      :locator [sec-path]
                                      :block-locator [sec-path {:type :heading :n 1}]
                                      :lines [start end]
                                      :content content})})

                   :else
                   (let [sec-path (mapv :step stack)
                         atype (cst-kind->anchor-type kind)
                         n-idx (inc (get occs [sec-path atype] 0))
                         occs' (assoc occs [sec-path atype] n-idx)]
                     {:idx (inc idx)
                      :stack stack
                      :seen-headings seen-headings
                      :occs occs'
                      :out (conj out {:id (str "b-" idx)
                                      :index idx
                                      :kind (name kind)
                                      :title (str (name kind) " #" n-idx)
                                      :locator [sec-path {:type atype :n n-idx}]
                                      :lines [start end]
                                      :content content})}))))
             {:idx 0 :stack [] :seen-headings {} :occs {} :out []}
             non-blank))))

(defn- slice-lines
  "Slices `lines` on `[start end)` and joins with newlines."
  [lines start end]
  (let [n (count lines)
        s (max 0 (min n (long start)))
        e (max s (min n (long end)))]
    (str/join "\n" (subvec lines s e))))

(defn- non-blank-gap-runs
  "Splits `[gap-start gap-end)` into non-blank line slices `[[s e] ...]`."
  [lines gap-start gap-end]
  (loop [i (long gap-start) cur-s nil out []]
    (if (>= i (long gap-end))
      (if cur-s (conj out [cur-s i]) out)
      (if (str/blank? (nth lines i ""))
        (if cur-s
          (recur (inc i) nil (conj out [cur-s i]))
          (recur (inc i) nil out))
        (recur (inc i) (or cur-s i) out)))))

(defn- clojure-blocks
  "Segments Clojure `text` via tree-sitter `clojure-anchors/elements` plus any
   top-level gaps/comments into ordered editable blocks."
  [host text]
  (let [norm (str/replace (str text) "\r\n" "\n")
        raw-lines (str/split norm #"\n" -1)
        lines (if (and (str/ends-with? norm "\n") (pos? (count raw-lines)))
                (vec (butlast raw-lines))
                raw-lines)
        total (count lines)
        elems (when (ts/available?)
                (clojure-anchors/elements host norm))]
    (if-not (seq elems)
      (vec (map-indexed (fn [idx [s e]]
                          {:id (str "b-" idx)
                           :index idx
                           :kind "code"
                           :title (str "Bloque L" (inc s) "-" e)
                           :locator []
                           :lines [s e]
                           :content (slice-lines lines s e)})
                        (non-blank-gap-runs lines 0 total)))
      (let [primaries (vec (remove #(= :docstring (:kind %)) elems))
            docs (filter #(= :docstring (:kind %)) elems)
            find-doc (fn [p]
                       (let [[ps pe] (:lines p)
                             want (if (= :ns (:selector-key p)) :ns-docstring :docstring)]
                         (first (filter (fn [d]
                                          (and (= want (:selector-key d))
                                               (= (:name p) (:name d))
                                               (>= (first (:lines d)) ps)
                                               (<= (second (:lines d)) pe)))
                                        docs))))
            ;; Walk line cursor across primaries so every gap/comment stays editable.
            {:keys [cursor raw-blocks]}
            (reduce (fn [{:keys [cursor raw-blocks]} p]
                      (let [[ps pe] (:lines p)
                            gaps (when (> ps cursor)
                                   (non-blank-gap-runs lines cursor ps))
                            with-gaps (into raw-blocks
                                            (map (fn [[gs ge]]
                                                   {:kind "code"
                                                    :title (str "Bloque L" (inc gs) "-" ge)
                                                    :locator []
                                                    :lines [gs ge]
                                                    :content (slice-lines lines gs ge)}))
                                            gaps)
                            d-el (find-doc p)
                            s' (max cursor ps)
                            block {:kind (name (:selector-key p))
                                   :form (:form p)
                                   :title (:name p)
                                   :locator [(:locator p)]
                                   :docstring (:text d-el)
                                   :docstring-locator (when d-el [(:locator d-el)])
                                   :lines [ps pe]
                                   :content (slice-lines lines s' pe)}]
                        {:cursor (max cursor pe)
                         :raw-blocks (conj with-gaps block)}))
                    {:cursor 0 :raw-blocks []}
                    primaries)
            tail-gaps (when (< cursor total)
                        (non-blank-gap-runs lines cursor total))
            all-blocks (into raw-blocks
                             (map (fn [[gs ge]]
                                    {:kind "code"
                                     :title (str "Bloque L" (inc gs) "-" ge)
                                     :locator []
                                     :lines [gs ge]
                                     :content (slice-lines lines gs ge)}))
                             tail-gaps)]
        (vec (map-indexed (fn [idx b]
                            (assoc b :id (str "b-" idx) :index idx))
                          all-blocks))))))

(defn- lines-overlap?
  "True when two `[start end)` half-open line intervals overlap."
  [[s1 e1] [s2 e2]]
  (and (number? s1) (number? e1) (number? s2) (number? e2)
       (< s1 e2) (< s2 e1)))

(defn- same-locator?
  "Matches block locator vector against an anchor's declared `:locator`."
  [block-loc doc-loc anchor-loc]
  (or (= block-loc anchor-loc)
      (and (some? doc-loc) (= doc-loc anchor-loc))))

(defn- anchor-for-block?
  "True when resolved/declared anchor row `a` refers to `block` on `rel-path`."
  [rel-path block a]
  (let [ap (normalize-rel-path (get-in a [:anchor :path]))
        aloc (vec (or (get-in a [:anchor :locator]) []))]
    (and (= ap rel-path)
         (or (same-locator? (:locator block) (:docstring-locator block) aloc)
             (= (:block-locator block) aloc)
             (lines-overlap? (:lines block) (:lines a))))))

(defn- type-for-block?
  "True when typed validation row `tr` binds `block` (or its docstring) on `rel-path`."
  [rel-path block tr]
  (let [anc (get-in tr [:target :anchor])]
    (when (map? anc)
      (let [ap (normalize-rel-path (:path anc))
            aloc (vec (or (:locator anc) []))]
        (and (= ap rel-path)
             (or (same-locator? (:locator block) (:docstring-locator block) aloc)
                 (= (:block-locator block) aloc)
                 (lines-overlap? (:lines block) (:lines tr))))))))

(defn- serialize-type-row
  "Normalizes a validation/type-binding entry into plain data for JSON/EDN."
  [tr]
  {:type (:type tr)
   :target (:target tr)
   :binding-kind (some-> (:binding-kind tr) name)
   :target-kind (some-> (:target-kind tr) name)
   :valid? (boolean (:valid? tr true))
   :errors (vec (or (:errors tr) []))
   :lines (:lines tr)
   :at (:at tr)})

(defn decompose-document
  "Decomposes `rel-path` under `root` into ordered structural blocks correlated
   with AST compaction (`outline`), project anchors (`anchors-list`), and
   universal type validation rows (`type-results`). `:content-hash` is the
   lower-case hex SHA-256 of the exact bytes on disk, the value a later write
   passes back as `:expected-hash`."
  [host root db anchors-list type-results rel-path]
  (let [{:keys [abs rel kind]} (safe-project-path root rel-path {:must-exist? true})
        raw-bytes (try (fs/read-all-bytes abs)
                       (catch Exception e
                         (err/raise :author/unreadable (str "cannot read UTF-8 file: " rel) {:path rel :cause (ex-message e)})))
        content-hash (write-seen/content-hash raw-bytes)
        text (String. ^bytes raw-bytes "UTF-8")
        raw-lines (str/split (str/replace text "\r\n" "\n") #"\n" -1)
        line-count (if (and (seq raw-lines) (= "" (peek raw-lines)))
                     (dec (count raw-lines))
                     (count raw-lines))
        raw-blocks (case kind
                     "markdown" (markdown-blocks text)
                     "clojure" (clojure-blocks host text)
                     [{:id "b-0"
                       :index 0
                       :kind "text"
                       :title rel
                       :locator []
                       :lines [0 line-count]
                       :content (str/replace text #"\n+$" "")}])
        file-anchors (vec (filter #(= rel (normalize-rel-path (get-in % [:anchor :path])))
                                  (or anchors-list [])))
        file-types (->> (or type-results (db/typed-nodes db))
                        (filter #(= rel (normalize-rel-path (get-in % [:target :anchor :path]))))
                        (mapv serialize-type-row))
        blocks (mapv (fn [b]
                       (let [b-anchors (vec (filter #(anchor-for-block? rel b %) file-anchors))
                             b-types (vec (filter #(type-for-block? rel b %) file-types))]
                         (assoc b
                                :anchors b-anchors
                                :types b-types
                                :valid? (every? :valid? b-types))))
                     raw-blocks)
        outline (ast-compact/compact-ast host rel text)]
    {:path rel
     :kind kind
     :content text
     :content-hash content-hash
     :line-count line-count
     :blocks blocks
     :outline outline
     :anchors file-anchors
     :types file-types}))

(defn recompose-document
  "Recomposes a sequence of edited block maps `[{:content s} ...]` into file text."
  [_kind blocks]
  (let [parts (into []
                    (comp (map #(str/trimr (str (or (:content %) (:text %) ""))))
                          (remove str/blank?))
                    blocks)]
    (if (empty? parts)
      ""
      (str (str/join "\n\n" parts) "\n"))))

(defn- reindex-blocks
  "Reassigns sequential 0-based `:index` across ordered `blocks`."
  [blocks]
  (vec (map-indexed (fn [i b] (assoc b :index i)) blocks)))

(defn move-block
  "Purely moves the block at 0-based `from-idx` to `to-idx` inside `blocks`,
   reindexing `:index`. Raises `:author/invalid-op` when either index is out
   of bounds."
  [blocks from-idx to-idx]
  (let [v (vec (or blocks []))
        n (count v)]
    (when-not (and (integer? from-idx) (integer? to-idx)
                   (<= 0 from-idx) (< from-idx n)
                   (<= 0 to-idx) (< to-idx n))
      (err/raise :author/invalid-op
                 "move-block indices out of bounds"
                 {:from-idx from-idx :to-idx to-idx :count n}))
    (if (= from-idx to-idx)
      (reindex-blocks v)
      (let [item (nth v from-idx)
            without (into (subvec v 0 from-idx) (subvec v (inc from-idx)))
            rebuilt (into (conj (subvec without 0 to-idx) item) (subvec without to-idx))]
        (reindex-blocks rebuilt)))))

(defn wrap-block
  "Purely wraps the `:content` of block `idx` with optional `:prefix` and
   `:suffix` lines (joined cleanly with newlines when non-blank)."
  [blocks idx {:keys [prefix suffix]}]
  (let [v (vec (or blocks []))
        n (count v)]
    (when-not (and (integer? idx) (<= 0 idx) (< idx n))
      (err/raise :author/invalid-op "wrap-block index out of bounds" {:idx idx :count n}))
    (let [b (nth v idx)
          body (str/trimr (str (or (:content b) (:text b) "")))
          parts (cond-> []
                  (and (string? prefix) (not (str/blank? prefix))) (conj prefix)
                  true (conj body)
                  (and (string? suffix) (not (str/blank? suffix))) (conj suffix))]
      (assoc v idx (assoc b :content (str/join "\n" parts))))))

(defn unwrap-block
  "Purely removes matching leading `:prefix` and/or trailing `:suffix` wrapper
   lines from block `idx`. When `:strict?` is true and neither wrapper matches,
   raises `:author/invalid-op`."
  [blocks idx {:keys [prefix suffix strict?]}]
  (let [v (vec (or blocks []))
        n (count v)]
    (when-not (and (integer? idx) (<= 0 idx) (< idx n))
      (err/raise :author/invalid-op "unwrap-block index out of bounds" {:idx idx :count n}))
    (let [b (nth v idx)
          body (str/trimr (str (or (:content b) (:text b) "")))
          pre-match? (and (string? prefix) (not (str/blank? prefix)) (str/starts-with? body (str prefix "\n")))
          after-pre (if pre-match? (subs body (inc (count prefix))) body)
          suf-match? (and (string? suffix) (not (str/blank? suffix)) (str/ends-with? after-pre (str "\n" suffix)))
          after-suf (if suf-match? (subs after-pre 0 (- (count after-pre) (inc (count suffix)))) after-pre)]
      (when (and strict? (not pre-match?) (not suf-match?))
        (err/raise :author/invalid-op "unwrap-block found no matching prefix/suffix" {:idx idx :prefix prefix :suffix suffix}))
      (assoc v idx (assoc b :content after-suf)))))

(defn extract-block
  "Purely splits block `idx` at 1-based/0-based positive line count `split-at`
   (`0 < split-at < line-count`) into two adjacent blocks `[before extracted]`,
   reindexing `:index`. Raises `:author/invalid-op` if `split-at` is out of range."
  [blocks idx {:keys [new-title split-at]}]
  (let [v (vec (or blocks []))
        n (count v)]
    (when-not (and (integer? idx) (<= 0 idx) (< idx n))
      (err/raise :author/invalid-op "extract-block index out of bounds" {:idx idx :count n}))
    (let [b (nth v idx)
          body (str/replace (str (or (:content b) (:text b) "")) "\r\n" "\n")
          lines (str/split body #"\n" -1)
          lc (count lines)
          k (long (or split-at 0))]
      (when-not (and (< 0 k) (< k lc))
        (err/raise :author/invalid-op
                   "extract-block requires 0 < :split-at < line-count"
                   {:idx idx :split-at split-at :line-count lc}))
      (let [first-part (assoc b :content (str/join "\n" (subvec lines 0 k)))
            second-part (assoc b
                               :id (str (:id b) "-ext")
                               :title (or new-title (str (:title b) " (extracted)"))
                               :locator []
                               :content (str/join "\n" (subvec lines k lc)))]
        (reindex-blocks
         (into (conj (subvec v 0 idx) first-part second-part)
               (subvec v (inc idx))))))))

(defn declaration-files
  "Sorted relative paths of every `*.clj` under `<root>/kimun/` (any depth),
   the set a project session loads its declarations from."
  [root]
  (let [dir (fs/path root "kimun")]
    (if (fs/directory? dir)
      (->> (fs/glob dir "**.clj")
           (filter fs/regular-file?)
           (map #(normalize-rel-path (str (fs/relativize root %))))
           sort
           vec)
      [])))

(defn declaration-target?
  "True when normalized relative path `rel` is a declaration file
   (`kimun/**/*.clj`)."
  [rel]
  (and (str/starts-with? rel "kimun/") (str/ends-with? rel ".clj")))

(defn- locked-of
  "The `{:file rel :text}` sources of the `.clj` packages pinned by `kimun.lock.edn`,
   from `:locked-sources` of `opts` (a collection, or a delay of one; the caller,
   above `kimun.lib.pkg`, resolves them). Checking a declaration without them would
   read the project without its pinned packages, so their absence is an error,
   `:authoring/locked-sources-required`."
  [opts]
  (if (contains? opts :locked-sources)
    (vec (force (:locked-sources opts)))
    (err/raise :authoring/locked-sources-required
               "checking a declaration needs the pinned package sources (`:locked-sources`)"
               {})))

(defn check-declarations!
  "Reads the project's declarations as they would be with `text` written to
   `rel` (a `kimun/**/*.clj` path): the files of `declaration-files` with `rel`
   replaced or added in memory, plus the pinned `kimun.lock.edn` sources `locked`
   (`{:file :text}`), through `kimun.lib.declare.declare/read-project`. Returns the
   read results; a project that no longer reads raises that `declare/*` error
   unchanged. Writes nothing."
  [root rel text locked]
  (let [others (remove #(= rel %) (declaration-files root))
        files (vec (concat [{:file rel :text text}]
                           (map (fn [f] {:file f :text (slurp (str (fs/path root f)))})
                                others)
                           locked))]
    (declare/read-project files)))

(defn- check-declarations-batch!
  "Validates a coherent batch of pending `kimun/**/*.clj` updates (`upserts`:
   `rel -> text`, `deletes`: `#{rel ...}`) against remaining files and pinned
   `kimun.lock.edn` sources `locked` via `declare/read-project` without touching disk."
  [root upserts deletes locked]
  (let [touched (into (set (keys upserts)) deletes)
        existing (remove #(contains? touched %) (declaration-files root))
        files (vec (concat (for [[rel txt] (sort-by key upserts)]
                             {:file rel :text txt})
                           (for [f existing]
                             {:file f :text (slurp (str (fs/path root f)))})
                           locked))]
    (when (seq files)
      (declare/read-project files))))

(defn save-documents!
  "Atomically prepares, validates, and writes multiple document `entries`
   (`[{:path :content :blocks :expected-hash :base :declarations-checked :delete?}]`)
   under `root` with cooperative write locking and exact rollback on failure.
   Declaration targets (`kimun/**/*.clj`) are validated together via
   `declare/read-project` before any file is modified, and optional `:guard`
   runs across every pending file before commit. With declaration targets,
   `:locked-sources` (the pinned package sources, or a delay of them) is required."
  [root entries {:keys [guard lock-path timeout-ms before-commit after-commit] :as opts}]
  (let [prepared
        (mapv (fn [{:keys [path content blocks expected-hash base declarations-checked delete?]}]
                (let [{:keys [abs rel kind]} (safe-project-path root path {:must-exist? false})
                      own-text (when-not delete?
                                 (cond
                                   (string? content) content
                                   (sequential? blocks) (recompose-document kind blocks)
                                   :else (err/raise :author/invalid-body
                                                    "save-documents! requires string :content or sequential :blocks"
                                                    {:path rel})))]
                  {:abs abs
                   :rel rel
                   :kind kind
                   :text own-text
                   :expected-hash expected-hash
                   :base base
                   :declarations-checked (boolean declarations-checked)
                   :delete? (boolean delete?)}))
              entries)
        by-rel (into {} (map (fn [p] [(:rel p) p])) prepared)
        res (write-seen/save-many!
             root
             prepared
             {:lock-path lock-path
              :timeout-ms timeout-ms
              :after-commit after-commit
              :before-commit
              (fn [resolved]
                (let [decl-items (filter #(declaration-target? (:rel %)) resolved)
                      needs-decl? (some (fn [{:keys [rel merged? deleted?]}]
                                          (or deleted? merged? (not (:declarations-checked (get by-rel rel)))))
                                        decl-items)]
                  (when (and (seq decl-items) needs-decl?)
                    (let [upserts (into {} (keep (fn [{:keys [rel deleted? final-text]}]
                                                   (when-not deleted? [rel final-text])))
                                        decl-items)
                          deletes (into #{} (keep (fn [{:keys [rel deleted?]}]
                                                    (when deleted? rel)))
                                        decl-items)]
                      (check-declarations-batch! root upserts deletes (locked-of opts))))
                  (when guard
                    (doseq [{:keys [rel deleted? final-text]} resolved
                            :when (not deleted?)]
                      (guard rel final-text)))
                  (when before-commit
                    (before-commit resolved))))})]
    (assoc res :files
           (mapv (fn [f]
                   (assoc f :kind (:kind (get by-rel (:path f)))))
                 (:files res)))))

(defn save-document!
  "Safely saves `:content` or `:blocks` to `rel-path` under `root`. Rejects path
   escapes and protected directories (`.git`, `.kimun`). With `:expected-hash`
   (the `:content-hash` read earlier) and the file no longer having that hash:
   with `:base` (the text read earlier) the edit is merged by lines over the
   current file (`kimun.kernel.projection.write/over-seen-version`), keeping changes made elsewhere, and
   overlapping changes raise `:authoring/conflict` with `:conflicts`; without
   `:base` it raises `:authoring/conflict`. Either way nothing is written on a
   conflict. A `kimun/**/*.clj` target is checked first, on the text to be
   written, with `check-declarations!` (unless the caller already did,
   `:declarations-checked true`): if the project would no longer read, the
   `declare/*` error propagates and nothing is written (that check needs
   `:locked-sources`, the pinned package sources). Then, when given,
   `:guard` `(fn [rel final-text])` runs on the same text (the `:before-write`
   hooks of `kimun.kernel.action.hooks/guard-write!`): what it raises
   propagates and nothing is written. Returns
   `{:path :kind :bytes :line-count :merged}`, `:merged` true when the written
   text is such a merge."
  [root rel-path {:keys [content blocks expected-hash base declarations-checked guard] :as body}]
  (let [{:keys [abs rel kind]} (safe-project-path root rel-path {:must-exist? false})
        own-text (cond
                   (string? content) content
                   (sequential? blocks) (recompose-document kind blocks)
                   :else (err/raise :author/invalid-body
                                    "save-document! requires string :content or sequential :blocks"
                                    {:path rel}))
        {merged? :merged? bytes-len :bytes line-count :line-count}
        (write-seen/save! abs rel own-text
                          {:expected-hash expected-hash
                           :base base
                           :before-write (fn [final-text merged?]
                                           (when (and (declaration-target? rel) (or merged? (not declarations-checked)))
                                             (check-declarations! root rel final-text (locked-of body)))
                                           (when guard
                                             (guard rel final-text)))})]
    {:path rel
     :kind kind
     :bytes bytes-len
     :line-count line-count
     :merged merged?}))

(defn apply-structural-edit!
  "Applies a structural block operation (`op` one of `:move`, `:wrap`, `:unwrap`,
   `:extract`) to `rel-path` under `root` and atomically persists via
   `save-document!` respecting `:expected-hash` and `:base`."
  [host root db anchors-list type-results rel-path op {:keys [expected-hash base guard] :as opts}]
  (let [doc (decompose-document host root db anchors-list type-results rel-path)
        blocks (:blocks doc)
        edited (case op
                 :move (move-block blocks (:from-idx opts) (:to-idx opts))
                 :wrap (wrap-block blocks (:idx opts) opts)
                 :unwrap (unwrap-block blocks (:idx opts) opts)
                 :extract (extract-block blocks (:idx opts) opts)
                 (err/raise :author/invalid-op (str "unknown structural op: " (pr-str op)) {:op op}))
        save-res (save-document! root rel-path
                                 (cond-> {:blocks edited
                                          :expected-hash (or expected-hash (:content-hash doc))
                                          :base base
                                          :guard guard}
                                   (contains? opts :locked-sources) (assoc :locked-sources (:locked-sources opts))))]
    (assoc save-res :op op :block-count (count edited))))

(defn apply-writeback!
  "Applies a pure `kimun.lib.declare.generate/writeback-plan` to disk through
   `save-document!`. Rejects uninvertible plans (`:author/uninvertible`). Options
   `:expected-hashes` (`{path sha}`), `:bases` (`{path base-text}`), and `:guard`."
  [root plan {:keys [expected-hashes bases guard] :as opts}]
  (when-not (:ok? plan)
    (err/raise :author/uninvertible
               "writeback plan contains uninvertible edits"
               {:uninvertible (:uninvertible plan)}))
  (let [written (mapv (fn [{:keys [path content edit-count]}]
                        (assoc (save-document! root path
                                               (cond-> {:content content
                                                        :expected-hash (get expected-hashes path)
                                                        :base (get bases path)
                                                        :guard guard}
                                                 (contains? opts :locked-sources)
                                                 (assoc :locked-sources (:locked-sources opts))))
                               :edit-count edit-count))
                      (:file-writes plan))]
    {:ok? true :written written :unchanged (:unchanged plan 0)}))
