(ns kimun.typing.typing
  "Universal typing validator (Ring 3, `docs/v2/drafts/arquitectura-anillos-plugins.md`):
   evaluates `(def-type …)` and `(type-of …)` bindings in `kimun.kernel.graph.db`
   uniformly across Markdown documents, sections, blocks, grapheme spans,
   Clojure definitions/namespaces/docstrings, and symbolic nodes."
  (:require [clojure.string :as str]
            [kimun.ports.interface.treesitter :as ts]
            [kimun.graph.interface.db :as db]
            [kimun.graph.interface.hierarchy :as hierarchy]
            [kimun.graph.interface.types :as types]
            [kimun.clojure.interface :as clojure-anchors]
            [kimun.anchoring.interface.declared :as declared-anchors]
            [kimun.markdown.interface.anchors :as anchors]
            [kimun.languages.interface.languages :as languages]
            [kimun.markdown.interface.ast :as ast]
            [kimun.markdown.interface.render :as render]
            [kimun.languages.interface.doc :as doc]))

(defn- memoize-fn
  "Memoizes unary function `f` per argument, caching nil values."
  [f]
  (let [cache (atom {})]
    (fn [k]
      (if (contains? @cache k)
        (get @cache k)
        (let [v (f k)]
          (swap! cache assoc k v)
          v)))))

(defn- merge-coll-field
  "Concatenates distinct elements from parent and child spec collections."
  [parent-v child-v]
  (let [norm (fn [v] (cond (nil? v) [] (string? v) [v] :else v))]
    (vec (distinct (concat (norm parent-v) (norm child-v))))))

(defn- effective-spec
  "Resolves the effective type spec map for `type-name` in `(db/types db)` by
   merging ancestor specs from root down to `type-name` under hierarchy index
   `hidx`. Returns nil when neither `type-name` nor any ancestor is registered."
  [hidx types-map type-name]
  (let [chain (reverse (cons type-name (hierarchy/ancestors hidx type-name)))
        specs (keep #(get-in types-map [% :spec]) chain)]
    (when (seq specs)
      (reduce (fn [acc sp]
                (let [merged (merge acc sp)]
                  (cond-> merged
                    (or (contains? acc :required-keys) (contains? sp :required-keys))
                    (assoc :required-keys (merge-coll-field (:required-keys acc) (:required-keys sp)))

                    (or (contains? acc :sections) (contains? sp :sections))
                    (assoc :sections (merge-coll-field (:sections acc) (:sections sp)))

                    (or (contains? acc :must-include) (contains? sp :must-include))
                    (assoc :must-include (merge-coll-field (:must-include acc) (:must-include sp))))))
              {}
              specs))))

(defn- kind-matches?
  "True when `expected` (keyword or coll of keywords) is compatible with
   resolved `:target-kind` and optional Clojure `:selector-key`."
  [expected {:keys [target-kind selector-key]}]
  (let [check-one
        (fn [ek]
          (case ek
            :document    (contains? #{:markdown :file :document} target-kind)
            :markdown    (= :markdown target-kind)
            :file        (contains? #{:file :markdown :code} target-kind)
            :section     (= :section target-kind)
            :block       (= :block target-kind)
            :span        (= :span target-kind)
            :code        (contains? #{:code :definition :ns} target-kind)
            :definition  (= :definition target-kind)
            :defn        (= :defn selector-key)
            :def         (= :def selector-key)
            :ns          (= :ns target-kind)
            :docstring   (= :docstring target-kind)
            :ns-docstring (= :ns-docstring selector-key)
            (= ek target-kind)))]
    (if (keyword? expected)
      (check-one expected)
      (boolean (some check-one expected)))))

(defn- slice-lines
  "Extracts line range `[s e)` from line vector `lines`."
  [lines [s e]]
  (str/join "\n" (subvec lines (long s) (long (min e (count lines))))))

(defn- fallback-block-text
  "Fallback plain text extraction when aligned spans are unavailable."
  [host text loc kind]
  (let [blocks (:children (ast/parse host text))
        idx (first (keep-indexed (fn [i a] (when (= loc (:locator a)) i))
                                 (if (= :section kind)
                                   (:sections (anchors/anchors host text))
                                   (:blocks (anchors/anchors host text)))))]
    (when (some? idx)
      (if (= :block kind)
        (let [b (nth blocks idx)]
          (or (:text b) (:blob b) (str/trimr (render/render host {:type :document :attrs {} :children [b]}))))
        (let [{:keys [blocks]} (anchors/anchors host text)
              sec (nth (:sections (anchors/anchors host text)) idx)
              ;; locate slice in AST blocks via section block count
              start (first (keep-indexed (fn [i b]
                                           (when (= (first (:locator sec)) (first (:section (:locator b))))
                                             i))
                                         blocks))]
          (when (some? start)
            (let [sub (subvec (vec (:children (ast/parse host text))) start (+ start (:blocks sec)))]
              (str/trimr (render/render host {:type :document :attrs {} :children sub})))))))))

(defn- resolve-anchor-target
  "Resolves an `{:anchor ...}` target using memoized readers and parsers,
   returning `{:ok? bool :error s :target-kind k :text s :front m :sections v ...}`."
  [host ctx anchor]
  (let [{:keys [read-cached doc-cached md-anchors-cached clj-elements-cached]} ctx
        t (try (declared-anchors/translate {:file "typing/validate" :line 0} anchor {:languages languages/default})
               (catch clojure.lang.ExceptionInfo e
                 {:error (ex-message e)}))]
    (if (:error t)
      {:ok? false :error (:error t)}
      (let [path (:path t)
            kind (:kind t)
            text (read-cached path)]
        (cond
          (nil? text)
          {:ok? false :error (str "file not found: " path)}

          (:steps t)
          {:ok? false :error (str "a recursive anchor ({:in …}) is not validated by type yet: " (pr-str (:locator anchor)) " in " path)}

          (= :file kind)
          (cond
            (= :markdown (:language t))
            (let [doc (doc-cached path text)]
              {:ok? true
               :target-kind :markdown
               :text text
               :front (:front doc)
               :sections (:sections doc)})

            (= :clojure (:language t))
            (let [doc (doc-cached path text)]
              {:ok? true
               :target-kind :code
               :text text
               :code (:code doc)})

            :else
            {:ok? true
             :target-kind :file
             :text text})

          (and (= :clojure (:language t)) (contains? #{:definition :ns :docstring} kind))
          (if-not (ts/available?)
            {:ok? false :error "tree-sitter pod is not available to resolve Clojure anchor"}
            (let [elems (clj-elements-cached path text)
                  matches (clojure-anchors/matching-elements elems (:locator t))]
              (cond
                (empty? matches)
                {:ok? false :error (str "Clojure anchor unresolved: " (pr-str (:locator t)) " in " path)}

                (> (count matches) 1)
                {:ok? false :error (str "Clojure anchor ambiguous (" (count matches) " matches): " (pr-str (:locator t)) " in " path)}

                :else
                (let [el (first matches)
                      [s e] (:lines el)
                      expected-doc-key (if (= :ns (:kind el)) :ns-docstring :docstring)
                      has-doc? (boolean
                                (some (fn [cand]
                                        (and (= expected-doc-key (:selector-key cand))
                                             (= (:name el) (:name cand))
                                             (>= (first (:lines cand)) s)
                                             (<= (second (:lines cand)) e)))
                                      elems))]
                  {:ok? true
                   :target-kind (:kind el)
                   :selector-key (:selector-key el)
                   :text (:text el)
                   :lines (:lines el)
                   :has-docstring? (if (= :docstring (:kind el)) true has-doc?)}))))

          (not (= :markdown (:language t)))
          {:ok? false :error (str "inner Markdown locator requires a Markdown file: " path)}

          :else
          (let [{:keys [an lines]} (md-anchors-cached path text)]
            (if (= :span kind)
              (let [r (anchors/span-anchor an (:locator t))]
                (if (:error r)
                  {:ok? false :error (or (:why r) (str "span anchor unresolved in " path))}
                  (let [blk-r (anchors/resolve-anchor an (:block (:locator t)))]
                    (cond-> {:ok? true
                             :target-kind :span
                             :text (:text r)}
                      (:lines blk-r) (assoc :lines (:lines blk-r))))))
              (let [r (anchors/resolve-anchor an (:locator t))]
                (if-not r
                  {:ok? false :error (str (name kind) " anchor unresolved in " path ": " (pr-str (:locator anchor)))}
                  (let [txt (if-let [ls (:lines r)]
                              (slice-lines lines ls)
                              (or (fallback-block-text host text (:locator t) kind) ""))
                        secs (when (= :section kind)
                               (:sections (doc/doc-of path txt)))]
                    (cond-> {:ok? true
                             :target-kind kind
                             :text txt}
                      (:lines r) (assoc :lines (:lines r))
                      secs (assoc :sections secs))))))))))))

(defn- symbolic-label
  "Extracts string label of a symbolic or literal node."
  [kind target]
  (case kind
    :term (:term target)
    :files (:files target)
    :generated (get-in target [:generated :path])
    :proposition (:proposition target)
    :literal (if (map? target) (str (:literal target)) (str target))
    (pr-str target)))

(defn- resolve-target
  "Resolves target node of a typed binding into `{:ok? bool ...}`."
  [host ctx {:keys [target kind]}]
  (if (= :anchor kind)
    (resolve-anchor-target host ctx (:anchor target))
    {:ok? true
     :target-kind kind
     :text (symbolic-label kind target)}))

(defn- check-constraints
  "Applies type `spec` constraints to `resolved` target map, returning a vector
   of human-readable error strings."
  [spec resolved]
  (let [text (or (:text resolved) "")
        errs (transient [])]
    (when (contains? spec :kind)
      (when-not (kind-matches? (:kind spec) resolved)
        (conj! errs (str "expected kind " (pr-str (:kind spec)) ", got " (pr-str (:target-kind resolved))))))
    (when (seq (:required-keys spec))
      (let [front (:front resolved)]
        (if-not (map? front)
          (conj! errs "missing YAML frontmatter for :required-keys")
          (doseq [k (:required-keys spec)
                  :let [ks (if (keyword? k) (name k) (str k))]]
            (when-not (contains? front ks)
              (conj! errs (str "missing required frontmatter key `" ks "`")))))))
    (when (seq (:sections spec))
      (let [present (into #{} (map :title) (:sections resolved))]
        (doseq [sec (:sections spec)]
          (when-not (contains? present sec)
            (conj! errs (str "missing required section `" sec "`"))))))
    (when (contains? spec :has-docstring?)
      (let [want (boolean (:has-docstring? spec))
            actual (cond
                     (= :code (:target-kind resolved))
                     (let [defs (get-in resolved [:code :definitions])]
                       (and (seq defs) (every? :has-docstring? defs)))

                     (contains? resolved :has-docstring?)
                     (boolean (:has-docstring? resolved))

                     :else false)]
        (when (not= want actual)
          (conj! errs (if want "missing required docstring" "unexpected docstring")))))
    (when (true? (:non-blank? spec))
      (when (str/blank? text)
        (conj! errs "content must not be blank")))
    (when-let [min-len (:min-length spec)]
      (when (< (count text) min-len)
        (conj! errs (str "length " (count text) " is below :min-length " min-len))))
    (when-let [max-len (:max-length spec)]
      (when (> (count text) max-len)
        (conj! errs (str "length " (count text) " exceeds :max-length " max-len))))
    (when-let [pat (:pattern spec)]
      (when-not (re-find (re-pattern pat) text)
        (conj! errs (str "content does not match :pattern " (pr-str pat)))))
    (when-let [inc-val (:must-include spec)]
      (let [reqs (if (string? inc-val) [inc-val] inc-val)]
        (doseq [sub reqs]
          (when-not (str/includes? text sub)
            (conj! errs (str "content must include " (pr-str sub)))))))
    (persistent! errs)))

(defn- resolve-context
  "Builds memoized resolution context over `host` and `:read-now`."
  [host {:keys [read-now]}]
  (let [read-cached (memoize-fn (or read-now (constantly nil)))
        doc-memo (atom {})
        doc-cached (fn [path text]
                     (or (get @doc-memo path)
                         (let [d (doc/doc-of path text)]
                           (swap! doc-memo assoc path d)
                           d)))
        md-memo (atom {})
        md-anchors-cached (fn [path text]
                            (or (get @md-memo path)
                                (let [v {:an (anchors/anchors host text {:spans (anchors/aligned-spans text) :leaves true})
                                         :lines (vec (str/split-lines text))}]
                                  (swap! md-memo assoc path v)
                                  v)))
        clj-memo (atom {})
        clj-elements-cached (fn [path text]
                              (if (contains? @clj-memo path)
                                (get @clj-memo path)
                                (let [v (when (ts/available?)
                                          (clojure-anchors/elements host text))]
                                  (swap! clj-memo assoc path v)
                                  v)))]
    {:read-cached read-cached
     :doc-cached doc-cached
     :md-anchors-cached md-anchors-cached
     :clj-elements-cached clj-elements-cached}))

(defn resolve-texts
  "Resolves `{:ok? :target-kind :selector-key :text :error}` for each typed target
   in `(db/typed-nodes db)` under `opts` (`:read-now`), keyed by `:target` node."
  ([host db] (resolve-texts host db {}))
  ([host db opts]
   (let [ctx (resolve-context host opts)]
     (reduce (fn [acc entry]
               (let [t (:target entry)]
                 (if (contains? acc t)
                   acc
                   (assoc acc t (resolve-target host ctx entry)))))
             {}
             (db/typed-nodes db)))))

(defn validate
  "Validates every type binding in `(db/typed-nodes db)` against its type
   definition in `(db/types db)` (supporting `rdfs:subClassOf` / dotted type
   inheritance). `opts`: `:read-now` `(fn [path] text-or-nil)`.
   Returns `{:ok? bool :checked n :valid n :invalid n :results [...]}`."
  ([host db] (validate host db {}))
  ([host db opts]
   (let [ctx (resolve-context host opts)
         hidx (hierarchy/db-index db)
         types-map (db/types db)
         bindings (sort-by (juxt :type #(pr-str (:target %))) (db/typed-nodes db))
         results (mapv (fn [entry]
                         (let [spec (effective-spec hidx types-map (:type entry))
                               resolved (when spec (resolve-target host ctx entry))
                               errors (cond
                                        (nil? spec) [(str "undefined type `" (:type entry) "`")]
                                        (not (:ok? resolved)) [(:error resolved)]
                                        :else (check-constraints spec resolved))]
                           (cond-> {:target (:target entry)
                                    :type (:type entry)
                                    :binding-kind (:kind entry)
                                    :target-kind (:target-kind resolved)
                                    :valid? (empty? errors)
                                    :errors (vec errors)
                                    :at (:at entry)}
                             (:lines resolved) (assoc :lines (:lines resolved)))))
                       bindings)
         total (count results)
         valid-count (count (filter :valid? results))
         invalid-count (- total valid-count)]
     {:ok? (zero? invalid-count)
      :checked total
      :valid valid-count
      :invalid invalid-count
      :results results})))
