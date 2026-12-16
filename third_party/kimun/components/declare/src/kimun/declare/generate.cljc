(ns kimun.declare.generate
  "Running the recipes of generated documents (docs/v2/drafts/diseno-generar.md). A recipe is
   a function of a declaration file (`(generated path recipe)`, registered by
   `kimun.lib.declare.declare`); here each one is called with ONE argument, `ask`, and must return
   either a string or a non-empty vector of block maps `[{:id string :text string :anchor
   optional-(at ...)-node} ...]`. Pure: it touches no disk (the text of an anchor is read
   through the injected `read-now`) and writes nothing; the command writes.

   `ask` is a map of functions over the propositions of the WHOLE project, with the results
   of `kimun.lib.declare.propositions` (plain Clojure data: `:term` is a string, `:r` a string):
   - `(:about ask) term` or `term {:exact true}`: the ROWS of `props/about` (its `:results`)
   - `(:about-path ask) path`: the rows of `props/about-path`
   - `(:members ask) pattern`: the project files a `(files pattern)` reaches
   - `(:terms ask)` (call it with no argument): the vector of `props/terms`
   - `(:propositions ask)` (call it with no argument): the plain propositions of the whole
     project, the same data `:about` queries, for a recipe that scans them in one pass instead
     of calling `:about` once per term
   - `(:text ask) node`: the current text of the region an `(at …)` node (or `{:anchor …}`)
     names (the whole file, a section, a block or a span), or nil when it does not resolve.
     A section or a block is its source lines, which need the block layer to align with the
     AST (`anchors/aligned-spans`); when it does not, nil.

   The recipe sees nothing else: it runs in the sci context of its file, where the vocabulary
   is the only thing beyond `clojure.core`. Errors are `kimun.kernel.base.err/raise` with
   `:declare/*` types: `bad-recipe` (it returned something that is neither a string nor a valid
   non-empty vector of blocks), `recipe` (it threw) and `timeout` (it took more than
   `:timeout-ms`), all with `:path`, `:file` and `:line` of its declaration."
  (:require [clojure.string :as str]
            [kimun.ports.interface.treesitter :as ts]
            [kimun.base.interface.err :as err]
            [kimun.base.interface.ref :as ref]
            [kimun.clojure.interface :as clojure-anchors]
            [kimun.declare.declare :as declare]
            [kimun.anchoring.interface.declared :as declared-anchors]
            [kimun.markdown.interface.anchors :as anchors]
            [kimun.languages.interface.languages :as languages]
            [kimun.declare.propositions :as props]))

(defn- memoize-fn
  "Memoizes a unary function `f` in an atom, caching nil results too."
  [f]
  (let [cache (atom {})]
    (fn [k]
      (if (contains? @cache k)
        (get @cache k)
        (let [v (f k)]
          (swap! cache assoc k v)
          v)))))

(defn- text-of
  "The text of the region `node` names, reading files through `read-now` and the anchors or
   Clojure elements of a path through `anchors-of` / `elements-of` (memoized by the caller);
   nil when it does not resolve, and for a recursive anchor (`{:in …}` steps), which this
   reader does not follow yet."
  [read-now anchors-of elements-of node]
  (let [anchor (when (map? node) (:anchor node))
        _ (when-not (and (map? anchor) (string? (:path anchor)))
            (err/raise :declare/recipe "`:text` takes an (at …) node: {:anchor {:path … :locator …}}" {:got (pr-str node)}))
        t (declared-anchors/translate {:file "ask :text" :line 0} anchor {:languages languages/default})
        text (read-now (:path t))]
    (when text
      (cond
        (= :file (:kind t)) text

        (:steps t) nil ; a recursive anchor ({:in …}) is not read as a region here yet

        (and (= :clojure (:language t)) (contains? #{:definition :ns :docstring} (:kind t)))
        (when (ts/available?)
          (let [matches (clojure-anchors/matching-elements (elements-of (:path t) text) (:locator t))]
            (when (= 1 (count matches))
              (:text (first matches)))))

        (not (= :markdown (:language t))) nil

        :else
        (let [{:keys [an lines]} (anchors-of (:path t) text)
              r (anchors/resolve-anchor an (:locator t))]
          (if (= :span (:kind t))
            (:text r)
            (when-let [[s e] (:lines r)]
              (str/join "\n" (subvec lines (long s) (long (min e (count lines))))))))))))

(defn ask-for
  "The `ask` map of the recipes. `propositions` are those of the whole project, `paths` the
   project files `:members` expands over, `read-now` `(fn [path] text-or-nil)`; `host` supplies
   the hasher of the anchors. Also carries memoized `:read-now`, `:anchors-of`, and
   `:elements-of` in metadata so `run-one` resolves block provenance without re-parsing files."
  [host {:keys [propositions paths read-now]}]
  (let [read-cached (memoize-fn (or read-now (constantly nil)))
        memo (atom {})
        anchors-of (fn [path text]
                     (or (get @memo path)
                         (let [v {:an (anchors/anchors host text {:spans (anchors/aligned-spans text) :leaves true})
                                  :lines (vec (str/split-lines text))}]
                           (swap! memo assoc path v)
                           v)))
        elem-memo (atom {})
        elements-of (fn [path text]
                      (if (contains? @elem-memo path)
                        (get @elem-memo path)
                        (let [v (when (ts/available?)
                                  (clojure-anchors/elements host text))]
                          (swap! elem-memo assoc path v)
                          v)))]
    ;; :about builds a hierarchy index over every proposition on each call;
    ;; with hundreds of recipes that made each recipe re-scan the whole
    ;; project (tutor_apoe finding (3), 2026-12-15). Memoize the ask queries:
    ;; propositions are fixed for the run, so answers cannot go stale.
    (let [about* (memoize-fn (fn [[term opts]] (:results (props/about propositions term opts))))
          about-path* (memoize-fn (fn [path] (:results (props/about-path propositions path))))
          members* (memoize-fn (fn [pattern] (props/members pattern paths)))
          terms* (memoize-fn (fn [_] (props/terms propositions)))]
      (with-meta
        {:about (fn ([term] (about* [term nil]))
                  ([term opts] (about* [term opts])))
         :about-path (fn [path] (about-path* path))
         :members (fn [pattern] (members* pattern))
         :terms (fn [] (terms* :all))
       :propositions (fn [] propositions)
         :text (fn [node] (text-of read-cached anchors-of elements-of node))}
        {::read-now read-cached
         ::anchors-of anchors-of
         ::elements-of elements-of}))))

(defn- fail-recipe
  "Raises the declared error `type` for the recipe `e` (`{:path :at}`) with `msg`."
  [type {:keys [path at]} msg data]
  (err/raise type (str (:file at) ":" (:line at) ": the recipe of `" path "` " msg)
             (merge {:path path :file (:file at) :line (:line at)} data)))

(defn assemble-blocks
  "Purely assembles validated `blocks` (`[{:text …} …]`) into a single document string:
   trims trailing CR/LF from each block's `:text`, joins them with `\"\\n\\n\"`, and
   terminates with a single `\"\\n\"`."
  [blocks]
  (str (str/join "\n\n" (map #(str/replace (:text %) #"[\r\n]+$" "") blocks)) "\n"))

(defn- validate-anchor
  "Validates and translates the non-nil `:anchor` node of block `idx` (`id`) for recipe `e`.
   Returns `{:anchor {:path :locator} :translated t}` or raises `:declare/bad-recipe`."
  [e idx id anchor-node]
  (let [anchor (when (map? anchor-node) (:anchor anchor-node))]
    (when-not (and (map? anchor) (string? (:path anchor)))
      (fail-recipe :declare/bad-recipe e
                   (str "block " idx " (" (pr-str id) ") has an invalid :anchor; expected an (at …) node {:anchor {:path … :locator …}}, got " (pr-str anchor-node))
                   {:block-index idx :block-id id}))
    (let [at (or (:at e) {:file (:path e) :line 0})
          t (try (declared-anchors/translate at anchor {:languages languages/default})
                 (catch clojure.lang.ExceptionInfo ex
                   (fail-recipe :declare/bad-recipe e
                                (str "block " idx " (" (pr-str id) ") has a malformed :anchor: " (ex-message ex))
                                {:block-index idx :block-id id :cause-type (:type (ex-data ex))})))]
      {:anchor anchor :translated t})))

(defn- validate-blocks
  "Validates that `blocks` is a non-empty vector of `{:id string :text string :anchor? …}`
   maps with non-blank unique `:id`s and valid optional `:anchor`s. Returns validated entries
   `[{:id :text :anchor :translated} …]` or raises `:declare/bad-recipe`."
  [e blocks]
  (when (empty? blocks)
    (fail-recipe :declare/bad-recipe e "must return a string or a non-empty vector of blocks, got []" {}))
  (loop [i 0
         seen #{}
         acc []]
    (if (= i (count blocks))
      acc
      (let [blk (nth blocks i)]
        (when-not (map? blk)
          (fail-recipe :declare/bad-recipe e
                       (str "block " i " must be a map, got " (pr-str blk))
                       {:block-index i}))
        (let [id (:id blk)
              text (:text blk)
              anchor-node (:anchor blk)]
          (when-not (and (string? id) (not (str/blank? id)))
            (fail-recipe :declare/bad-recipe e
                         (str "block " i " must have a non-blank string :id, got " (pr-str id))
                         {:block-index i}))
          (when (contains? seen id)
            (fail-recipe :declare/bad-recipe e
                         (str "duplicate block :id " (pr-str id) " at block " i)
                         {:block-index i :block-id id}))
          (when-not (string? text)
            (fail-recipe :declare/bad-recipe e
                         (str "block " i " (" (pr-str id) ") must have a string :text, got " (pr-str text))
                         {:block-index i :block-id id}))
          (let [validated-anchor (when (some? anchor-node)
                                   (validate-anchor e i id anchor-node))]
            (recur (inc i)
                   (conj seen id)
                   (conj acc {:id id
                              :text text
                              :anchor (:anchor validated-anchor)
                              :translated (:translated validated-anchor)}))))))))

(defn- resolve-origin*
  "The `:origin` of `resolve-origin` without its `:ref`."
  [read-now anchors-of elements-of {:keys [anchor translated]}]
  (when anchor
    (let [path (:path translated)
          locator (:locator anchor)
          kind (:kind translated)
          text (when read-now (read-now path))]
      (cond
        (nil? text)
        {:path path :locator locator :kind kind :status :file-missing}

        (= :file kind)
        {:path path :locator locator :kind :file :status :resolved}

        (and (= :clojure (:language translated)) (contains? #{:definition :ns :docstring} kind))
        (if-not (ts/available?)
          {:path path :locator locator :kind kind :status :unresolved}
          (let [matches (clojure-anchors/matching-elements (elements-of path text) (:locator translated))]
            (cond
              (empty? matches) {:path path :locator locator :kind kind :status :unresolved}
              (= 1 (count matches)) (cond-> {:path path :locator locator :kind kind :status :resolved}
                                      (:lines (first matches)) (assoc :lines (:lines (first matches))))
              :else {:path path :locator locator :kind kind :status :ambiguous})))

        (not (= :markdown (:language translated)))
        {:path path :locator locator :kind kind :status :unsupported}

        :else
        (let [{:keys [an]} (anchors-of path text)
              r (anchors/resolve-anchor an (:locator translated))]
          (if r
            (cond-> {:path path :locator locator :kind kind :status :resolved}
              (:lines r) (assoc :lines (:lines r)))
            {:path path :locator locator :kind kind :status :unresolved}))))))

(defn- resolve-origin
  "Purely resolves the provenance `:origin` for a validated block entry `{:anchor :translated}`
   using `read-now`, `anchors-of`, and `elements-of`, with `:ref`, the canonical reference of
   the anchor (its graph node id). Returns nil when `:anchor` is nil/absent."
  [read-now anchors-of elements-of {:keys [anchor] :as entry}]
  (when anchor
    (assoc (resolve-origin* read-now anchors-of elements-of entry)
           :ref (ref/endpoint-ref {:anchor anchor}))))

(defn run-one
  "Runs the recipe `e` (`{:path :at :fn}`) with `ask` under the time limit `timeout-ms` and
   returns `{:text s}` when it returned a string, or `{:text assembled :blocks [...]}` when
   it returned a non-empty vector of block maps, or raises a declared error (see the
   namespace docstring)."
  [e ask timeout-ms]
  (let [r (try (declare/run-limited (:file (:at e)) timeout-ms (fn [] ((:fn e) ask)))
               (catch clojure.lang.ExceptionInfo ex
                 (if (= :declare/timeout (:type (ex-data ex)))
                   (fail-recipe :declare/timeout e (str "took more than " timeout-ms " ms (an endless loop?); it was abandoned")
                                (cond-> {:timeout-ms timeout-ms} (:member e) (assoc :member (:member e))))
                   (fail-recipe :declare/recipe e (str "failed: " (ex-message ex))
                                (cond-> {} (:member e) (assoc :member (:member e))))))
               (catch Throwable ex
                 (fail-recipe :declare/recipe e (str "failed: " (or (ex-message ex) (str (class ex))))
                              (cond-> {} (:member e) (assoc :member (:member e))))))]
    (cond
      (string? r)
      {:text r}

      (vector? r)
      (let [validated (validate-blocks e r)
            read-now (::read-now (meta ask))
            anchors-of (::anchors-of (meta ask))
            elements-of (::elements-of (meta ask))
            resolved (mapv (fn [{:keys [id text] :as entry}]
                             {:id id
                              :text text
                              :origin (resolve-origin read-now anchors-of elements-of entry)})
                           validated)]
        {:text (assemble-blocks resolved)
         :blocks resolved})

      :else
      (fail-recipe :declare/bad-recipe e
                   (str "must return a string or a non-empty vector of blocks, it returned " (pr-str r))
                   {}))))

(defn run
  "Runs every recipe of `recipes` (`declare/recipes`) in order of path, each under `timeout-ms`
   (default `declare/default-timeout-ms`), and returns `[{:path :text :declared-at {:file
   :line}}]`, plus `:blocks` when the recipe returned a vector of blocks. The first failure is
   raised and nothing is returned: the caller writes after all have run. `ctx` is the one of
   `ask-for`."
  [host recipes ctx {:keys [timeout-ms] :or {timeout-ms declare/default-timeout-ms}}]
  (let [ask (ask-for host ctx)]
    (mapv (fn [e]
            (let [{:keys [text blocks]} (run-one e ask timeout-ms)]
              (cond-> {:path (:path e) :text text :declared-at (:at e)}
                blocks (assoc :blocks blocks))))
          (sort-by :path recipes))))

(defn select-recipes
  "Filters `recipes` (`declare/recipes`) by a collection or set of normalized `paths`, returning
   matching recipes deduplicated in path order; nil or empty `paths` returns all recipes in path
   order. Raises `:declare/unknown-generated` with `{:path p :declared […]}` if any requested
   path has no declared recipe."
  [recipes paths]
  (let [ordered (vec (sort-by :path recipes))]
    (if-not (seq paths)
      ordered
      (let [declared (mapv :path ordered)
            by-path (reduce (fn [m e] (if (contains? m (:path e)) m (assoc m (:path e) e))) {} ordered)]
        (doseq [p paths]
          (when-not (contains? by-path p)
            (err/raise :declare/unknown-generated
                       (str "no generated recipe declared for `" p "`"
                            (if (seq declared)
                              (str "; declared: " (str/join ", " declared))
                              " (none declared)"))
                       {:path p :declared declared})))
        (mapv by-path (sort (set paths)))))))

(defn projection
  "The projection declaration (docs/v2/principios.md, principle 2) of the preview entry `out`
   (as `run` returns it) of recipe `e`: `{:rules \"receta <name> en <file>:<line>\" :conserves
   :part :check :origin-per-block :lost {:blocks-without-origin n}}`, `<name>` the symbol the
   recipe was written as (`anónima` for an inline `fn`) and `n` the blocks whose `:origin` is
   nil; a recipe that returns a string is one block without origin."
  [e out]
  {:rules (str "receta " (or (:name e) "anónima") " en " (:file (:at e)) ":" (:line (:at e)))
   :conserves :part
   :check :origin-per-block
   :lost {:blocks-without-origin (if (contains? out :blocks)
                                   (count (remove :origin (:blocks out)))
                                   1)}})

(defn preview
  "Purely previews generated documents from `recipes` (`declare/recipes`) by reusing `run` and
   touching no disk; each entry also carries its `:projection` (`projection`). Optionally filters to a collection/set of requested normalized paths (either
   via `:paths` in `opts`, a `paths` collection as 4th argument, or `[host recipes ctx paths
   opts]`): validates every requested path is declared (`:declare/unknown-generated`),
   deduplicates in path order, and runs only the selected recipes."
  ([host recipes ctx] (preview host recipes ctx {}))
  ([host recipes ctx opts-or-paths]
   (let [opts (if (or (nil? opts-or-paths) (map? opts-or-paths))
                (or opts-or-paths {})
                {:paths opts-or-paths})
         selected (select-recipes recipes (:paths opts))
         by-path (into {} (map (juxt :path identity)) selected)]
     (mapv #(assoc % :projection (projection (by-path (:path %)) %))
           (run host selected ctx (dissoc opts :paths)))))
  ([host recipes ctx paths opts]
   (preview host recipes ctx (assoc (or opts {}) :paths paths))))

(defn forbidden
  "Why the generated path `p` (relative to the root, normalized) may not be written, or nil:
   under `kimun/` (the declarations are the source, a recipe may not overwrite them) or under
   `.git/` or `.kimun/`."
  [p]
  (let [first-seg (first (str/split (str p) #"/"))]
    (case first-seg
      "kimun" "it is under kimun/, where the declarations live"
      ".git" "it is under .git/"
      ".kimun" "it is under .kimun/, the store"
      nil)))

(defn reversibility
  "Checks whether a `preview` entry satisfies the reversible-projection subset
   (`task-documentos-reversibles-generados-desde-el-grafo`): non-empty `:blocks`,
   every block carrying a `:resolved` `:origin`, zero `:lost` blocks, and
   pairwise distinct `:origin :ref` values. Returns `{:reversible? :reasons
   :block-count :resolved-origins}`."
  [preview-entry]
  (let [blocks (:blocks preview-entry)
        origins (keep :origin blocks)
        resolved (filter #(= :resolved (:status %)) origins)
        refs (keep :ref origins)
        dup-refs (->> (frequencies refs) (filter #(> (val %) 1)) (mapv key) sort vec)
        reasons (cond-> []
                  (not (and (vector? blocks) (pos? (count blocks))))
                  (conj "preview entry has no :blocks vector")

                  (not= (count resolved) (count (or blocks [])))
                  (conj "not every block has a :resolved :origin")

                  (pos? (get-in preview-entry [:projection :lost :blocks-without-origin] 0))
                  (conj "projection reports :lost :blocks-without-origin > 0")

                  (seq dup-refs)
                  (conj (str "duplicate :origin :ref across blocks: " (str/join ", " dup-refs))))]
    {:reversible? (empty? reasons)
     :reasons reasons
     :block-count (count (or blocks []))
     :resolved-origins (count resolved)}))

(defn- splice-lines-text
  "Replaces 0-based half-open line range `[start end)` in `file-text` with `new-text`."
  [file-text [start end] new-text]
  (let [norm (str/replace (str file-text) "\r\n" "\n")
        had-nl? (str/ends-with? norm "\n")
        raw-lines (str/split norm #"\n" -1)
        lines (if (and had-nl? (pos? (count raw-lines)))
                (vec (butlast raw-lines))
                raw-lines)
        n (count lines)
        s (max 0 (min n (long start)))
        e (max s (min n (long end)))
        replacement (str/split (str/replace (str/replace (str new-text) "\r\n" "\n") #"[\r\n]+$" "") #"\n" -1)
        joined (str/join "\n" (concat (subvec lines 0 s) replacement (subvec lines e n)))]
    (if (and (pos? (count joined)) (or had-nl? (str/ends-with? (str new-text) "\n")))
      (str joined "\n")
      joined)))

(defn writeback-plan
  "Purely computes source writebacks for `edited-blocks` (`[{:id :text} ...]`)
   against `preview-entry` using `read-now`. Unchanged blocks are skipped; any
   modified edit touching a missing/unresolved block, a shared `:origin :ref`,
   or a non-block `:span` kind makes `{:ok? false :uninvertible [...]}`. When
   all edits invert cleanly, returns `{:ok? true :edits [...] :file-writes
   [{:path :content :edit-count}] :unchanged n}` without touching disk."
  [read-now preview-entry edited-blocks]
  (let [orig-blocks (or (:blocks preview-entry) [])
        by-id (into {} (map (juxt :id identity)) orig-blocks)
        ref-counts (frequencies (keep #(get-in % [:origin :ref]) orig-blocks))
        norm-trim #(str/replace (str (or % "")) #"[\r\n]+$" "")
        classified
        (for [{:keys [id text]} edited-blocks
              :let [orig (get by-id id)
                    origin (:origin orig)
                    kind (:kind origin)
                    lines (:lines origin)
                    old-t (some-> (:text orig) norm-trim)
                    new-t (norm-trim text)
                    changed? (or (nil? orig) (not= old-t new-t))]]
          (cond
            (not changed?)
            {:status :unchanged :id id}

            (nil? orig)
            {:status :uninvertible :id id :reason :unknown-block}

            (not= :resolved (:status origin))
            {:status :uninvertible :id id :origin origin :reason :unresolved-origin}

            (> (get ref-counts (:ref origin) 0) 1)
            {:status :uninvertible :id id :origin origin :reason :shared-origin}

            (not (or (= :file kind) (and (vector? lines) (= 2 (count lines)))))
            {:status :uninvertible :id id :origin origin :reason :non-block-origin}

            :else
            (let [src-text (when read-now (read-now (:path origin)))]
              (if (nil? src-text)
                {:status :uninvertible :id id :origin origin :reason :file-missing}
                {:status :edit
                 :id id
                 :path (:path origin)
                 :origin origin
                 :before-text (:text orig)
                 :after-text text}))))
        uninvertible (vec (filter #(= :uninvertible (:status %)) classified))
        edits (vec (filter #(= :edit (:status %)) classified))
        unchanged (count (filter #(= :unchanged (:status %)) classified))]
    (if (seq uninvertible)
      {:ok? false :uninvertible uninvertible :edits [] :file-writes [] :unchanged unchanged}
      (let [file-writes
            (->> edits
                 (group-by :path)
                 (sort-by key)
                 (mapv (fn [[path path-edits]]
                         (let [initial (str (read-now path))
                               file-edit (first (filter #(= :file (get-in % [:origin :kind])) path-edits))
                               final-text (if file-edit
                                            (let [t (str/replace (str (:after-text file-edit)) #"[\r\n]+$" "")]
                                              (if (empty? t) "" (str t "\n")))
                                            (reduce (fn [acc e]
                                                      (splice-lines-text acc (get-in e [:origin :lines]) (:after-text e)))
                                                    initial
                                                    (sort-by #(long (first (get-in % [:origin :lines]))) > path-edits)))]
                           {:path path :content final-text :edit-count (count path-edits)}))))]
        {:ok? true :edits edits :file-writes file-writes :unchanged unchanged}))))
