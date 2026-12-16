(ns kimun.ops.sdk.corpus
  "Corpus operations of the Kernel SDK over the project's files: link recovery and lint, section search, text search and BM25 ranking."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kimun.analysis.interface.search :as text-search]
            [kimun.declare.interface.authoring :as authoring]
            [kimun.declare.interface.propositions :as props]
            [kimun.graph.interface.db :as graph-db]
            [kimun.links.interface.core :as links]
            [kimun.links.interface.recovery :as links-recovery]
            [kimun.ops.sdk.files :as sdk-files]))

(defn- term-title
  "The display title of a term: its last dotted/slashed segment, underscores
   as spaces."
  [t]
  (let [seg (last (str/split (str t) #"[./]"))]
    (if (str/blank? seg) (str t) (str/replace seg "_" " "))))

(defn- propositions-by-term
  "`{term [proposition …]}`: every proposition mentioning the term on either side."
  [props]
  (reduce (fn [m p]
            (reduce (fn [m side]
                      (let [n (get p side)]
                        (if (and (map? n) (contains? n :term))
                          (update m (:term n) (fnil conj []) p)
                          m)))
                    m [:a :b]))
          {} props))

(defn- local-name
  "The part of a relation name after the last `/`."
  [r]
  (last (str/split (str r) #"/")))

(defn- instance-types
  "`{term #{direct type …}}` from membership propositions: any `isa` (the
   kernel builtin, bare or context-qualified) and `rdf:type`."
  [props]
  (reduce (fn [m p]
            (let [r (str (:r p)) a (get-in p [:a :term]) b (get-in p [:b :term])]
              (if (and a b (or (= "isa" (local-name r))
                               (contains? #{"rdf/type" "vocab.rdf/type"} r)))
                (update m a (fnil conj #{}) b)
                m)))
          {} props))

(defn- title-props
  "The `title`/`label` propositions (dcterms:title, rdfs:label and qualified
   spellings) with their text value, in order."
  [props]
  (vec (for [p props
             :when (contains? #{"title" "label"} (local-name (:r p)))
             :let [b (:b p)
                   ;; a plain string literal (dcterms/title x "text") is the common case
                   ;; (tutor_apoe, 2026-12-15); typed/lang literals and terms too
                   v (cond (string? b) b
                           (map? b) (or (:literal b) (when (contains? b :term) (:term b))))]
             :when (string? v)]
         (assoc p :_title v))))

(defn- declared-titles
  "`{term title}` from `title`/`label` propositions: the first declared wins."
  [tprops]
  (reduce (fn [m p]
            (let [a (get-in p [:a :term])]
              (if (and a (not (contains? m a)))
                (assoc m a (:_title p))
                m)))
          {} tprops))

(defn- prop-paths
  "The file paths a proposition is provenance-linked to: its `:source`, its
   `:sources`, and either side's anchor path."
  [p]
  (into #{}
        (concat [(get-in p [:source :path]) (get-in p [:a :anchor :path]) (get-in p [:b :anchor :path])]
                (map :path (:sources p)))))

(defn- resolve-title
  "The hit's title: its own declared title; else a title declared by a term
   read from the same file (provenance paths); else the title of a term it
   co-occurs with in a proposition (the id ↔ path link); else the id's last
   segment. (A file-path term and its frontmatter id are different terms:
   tutor_apoe alert, 2026-12-15.)"
  [hit-id titles by-source by-term]
  (or (get titles hit-id)
      (some (fn [p] (some #(get by-source %) (prop-paths p)))
            (get by-term hit-id))
      (some (fn [p]
              (let [other (if (= hit-id (get-in p [:a :term]))
                            (get-in p [:b :term])
                            (get-in p [:a :term]))]
                (get titles other)))
            (get by-term hit-id))
      (term-title hit-id)))

(defn search-terms-in-db
  "Ranked lexical search over the graph's terms (K6): every term of `db`
   becomes a BM25 document (its id, its ancestors, and the propositions that
   mention it), so `corpus-rank` ranks terms, not files. Options: `:k` (10),
   `:class` (keep terms that are the class, descend from it by
   `rdfs:subClassOf`/dotted ancestors, or are instances of it or of a
   descendant — membership by `isa`/`rdf:type`). Answers
   `[{:id :title :score :tags}]` in rank order, `:title` the declared
   title/label when there is one (else the id's last segment), `:tags` the
   ancestors; deterministic (BM25 with the id as tie-break). No embeddings
   in kimun: lexical only."
  [db query opts]
  (let [opts (or opts {})
        k (try (long (or (:k opts) 10)) (catch #?(:clj Exception :cljs :default) _ 10))
        klass (when (some? (:class opts)) (str (:class opts)))
        all-terms (graph-db/terms db)
        props (:propositions db)
        by-term (propositions-by-term props)
        anc-of (into {} (map (fn [t] [(:term t) (set (:ancestors t))])) all-terms)
        types-of (instance-types props)
        in-class? (fn [t]
                    (or (= klass (:term t))
                        (contains? (anc-of (:term t) #{}) klass)
                        (boolean (some (fn [ty] (or (= klass ty)
                                                    (contains? (anc-of ty #{}) klass)))
                                       (get types-of (:term t) #{})))))
        kept (filterv (fn [t] (or (nil? klass) (in-class? t))) all-terms)
        index (into {} (map (juxt :term identity)) kept)
        tprops (title-props props)
        titles (declared-titles tprops)
        by-source (reduce (fn [m p]
                            (reduce (fn [m path]
                                      (if (and path (not (contains? m path)))
                                        (assoc m path (:_title p))
                                        m))
                                    m (prop-paths p)))
                          {} tprops)
        docs (mapv (fn [t]
                     {:path (:term t)
                      :text (str/join " " (into [(:term t)]
                                                (concat (:ancestors t)
                                                        (map #(pr-str %) (get by-term (:term t))))))})
                   kept)]
    (mapv (fn [h]
            (let [t (get index (:path h))]
              {:id (:path h)
               :title (resolve-title (:path h) titles by-source by-term)
               :score (:score h)
               :tags (vec (:ancestors t))}))
          (text-search/corpus-rank docs (str query) {:limit (max 1 k)}))))

(defn- id-matches?
  "True when hit id `hit` names expected id `e`: equal, or `e` is its last
   segment after `/` (a context-qualified term)."
  [hit e]
  (let [h (str hit) e (str e)]
    (or (= h e) (str/ends-with? h (str "/" e)))))

(defn- term-tags
  "Every term or string a proposition about `t` points to, plus its ancestors:
   what a `topic:*` style expected tag is matched against."
  [by-term hit]
  (into (set (:tags hit))
        (keep (fn [p] (let [b (:b p)]
                        (cond (string? b) b
                              (map? b) (or (:term b) (:literal b))))))
        (get by-term (:id hit))))

(defn search-eval-in-db
  "Evaluates `search-terms-in-db` against a question set (tutor_apoe, 2026-12-15):
   `questions` `[{:id :question :expected_atom_ids [...] :expected_tags [...]}]`
   (string or keyword keys). For each question the ranked hits (depth
   `:depth`, default 20) give `:rank` (1-based position of the first expected
   id, nil when absent) and `:top` (the top `:k` ids). Questions with no
   expected ids are out of coverage: they report their `:max-score` (should be
   low) and do not count. Aggregate `{:n :hit-at-1 :hit-at-k :mrr :tag-hit-at-k :k}`;
   `:tag-hit-at-k` over the questions that name expected tags. Options also
   pass `:class` to the search. Deterministic, like the search."
  [db questions opts]
  (let [opts (or opts {})
        k (long (or (:k opts) 5))
        depth (max k (long (or (:depth opts) 20)))
        by-term (propositions-by-term (:propositions db))
        g (fn [q key] (or (get q key) (get q (name key))))
        rows (vec (for [q questions
                        :let [expected (vec (g q :expected_atom_ids))
                              tags (vec (g q :expected_tags))
                              hits (search-terms-in-db db (str (g q :question))
                                                       (cond-> {:k depth}
                                                         (:class opts) (assoc :class (:class opts))))
                              rank (some (fn [[i h]] (when (some #(id-matches? (:id h) %) expected) (inc i)))
                                         (map-indexed vector hits))
                              topk (take k hits)]]
                    (cond-> {:id (str (g q :id))
                             :top (mapv :id topk)
                             :covered? (boolean (seq expected))}
                      (seq expected) (assoc :rank rank)
                      (empty? expected) (assoc :max-score (or (:score (first hits)) 0.0))
                      (seq tags) (assoc :tag-hit? (boolean (some (fn [h] (some (term-tags by-term h) tags)) topk))))))
        covered (filterv :covered? rows)
        n (count covered)
        ratio (fn [pred] (if (pos? n) (double (/ (count (filter pred covered)) n)) 0.0))
        tagged (filterv #(contains? % :tag-hit?) covered)]
    {:k k
     :aggregate {:n n
                 :hit-at-1 (ratio #(= 1 (:rank %)))
                 :hit-at-k (ratio #(and (:rank %) (<= (:rank %) k)))
                 :mrr (if (pos? n) (/ (reduce + (map #(if (:rank %) (/ 1.0 (:rank %)) 0.0) covered)) n) 0.0)
                 :tag-hit-at-k (if (seq tagged)
                              (double (/ (count (filter :tag-hit? tagged)) (count tagged)))
                              nil)}
     :questions (mapv #(dissoc % :covered?) covered)
     :out-of-coverage (mapv #(select-keys % [:id :max-score :top]) (remove :covered? rows))}))

(defn- link-lookup
  "The `kimun.lib.links.resolver` lookup over the project files `files`: a
   target (its `#Section` dropped) names the files whose name without
   extension it is (`:store`, the files kimun sees through git), else the
   file at that path next to the linking document or from the root (`:path`)."
  [files]
  (let [present (set files)
        by-stem (group-by links-recovery/stem files)]
    (fn [{:keys [target from]}]
      (let [base (first (str/split (str target) #"#" 2))
            near (when from
                   (some-> (fs/parent from) (fs/path base) fs/normalize str
                           authoring/normalize-rel-path))]
        (concat (map (fn [p] {:path p :source :store}) (get by-stem base))
                (for [p (distinct (remove nil? [near (authoring/normalize-rel-path base)]))
                      :when (contains? present p)]
                  {:path p :source :path}))))))

(defn- recover-links
  "`kimun.lib.links.core/recover-links` of project file `path` over `files`."
  [root read-now files path {:keys [depth]}]
  (let [rel (authoring/normalize-rel-path (str path))]
    (authoring/safe-project-path root rel {:must-exist? true})
    (links/recover-links rel {:lookup (link-lookup files)
                              :content #(or (read-now %) "")
                              :depth (or depth 1)})))

(defn- lint-links
  "`{:count :problems}`: one problem per unresolved link of each file of
   `files` matching glob `pattern`."
  [read-now files pattern]
  (let [lookup (link-lookup files)
        problems (vec (for [f (props/members pattern files)
                            :let [text (read-now f)]
                            :when (string? text)
                            l (:links (links/recover-links f {:lookup lookup :content #(or (read-now %) "")}))
                            :when (not (:resolved l))]
                        (cond-> {:doc f :kind "links/unresolved" :target (:target l)
                                 :reason (some-> (:reason l) name)}
                          (:predicate l) (assoc :predicate (:predicate l)))))]
    {:count (count problems) :problems problems}))

(defn lint-links-project
  "Lints unresolved `[[links]]` across project Markdown files matching `pattern`
   (default `**/*.md`) under project directory `root`."
  ([root] (lint-links-project root "**/*.md"))
  ([root pattern]
   (let [r (str root)]
     (lint-links (sdk-files/project-reader r) (sdk-files/repo-file-list r) (str pattern)))))

;; -------------------------------------- end graph analysis and text links

(defn fns
  "The `corpus` entries of the SDK map (`kimun.ops.sdk/make-sdk-fns`). `ctx` holds the
   project `:root`, `:current-db` (live db thunk), `:read-now`, `:ensure-writable!`,
   `:session-box` and `:repo-files` (project file list thunk)."
  [{:keys [root current-db read-now ensure-writable! session-box repo-files]}]
  (let [_ nil]
    {'links-recover
     (fn
       ([path] (recover-links root read-now (repo-files) path {}))
       ([path opts] (recover-links root read-now (repo-files) path (or opts {}))))

     'links-lint
     (fn
       ([] (lint-links read-now (repo-files) "**/*.md"))
       ([pattern] (lint-links read-now (repo-files) (str pattern))))

     'sections-find
     (fn
       ([query]
        (let [md-docs (keep (fn [p]
                              (when (or (str/ends-with? p ".md") (str/ends-with? p ".markdown"))
                                (when-let [t (read-now p)] {:path p :text t})))
                            (repo-files))]
          (text-search/sections-find md-docs query {})))
       ([query opts]
        (let [md-docs (keep (fn [p]
                              (when (or (str/ends-with? p ".md") (str/ends-with? p ".markdown"))
                                (when-let [t (read-now p)] {:path p :text t})))
                            (repo-files))]
          (text-search/sections-find md-docs query (or opts {})))))

     'text-search
     (fn
       ([query]
        (text-search/repo-text-search
         (keep (fn [p] (when-let [t (read-now p)] {:path p :text t})) (repo-files))
         query {}))
       ([query opts]
        (text-search/repo-text-search
         (keep (fn [p] (when-let [t (read-now p)] {:path p :text t})) (repo-files))
         query (or opts {}))))

     'corpus-rank
     (let [run-rank (fn [query opts]
                      (let [docs (keep (fn [p] (when-let [t (read-now p)] {:path p :text t})) (repo-files))
                            props (:propositions (current-db))
                            neighbors (reduce (fn [m p]
                                                (let [pa (get-in p [:a :anchor :path])
                                                      pb (get-in p [:b :anchor :path])]
                                                  (if (and pa pb (not= pa pb))
                                                    (-> m
                                                        (update pa (fnil conj #{}) pb)
                                                        (update pb (fnil conj #{}) pa))
                                                    m)))
                                              {}
                                              props)]
                        (text-search/corpus-rank docs query (assoc (or opts {}) :graph-neighbors neighbors))))]
       (fn
         ([query] (run-rank query {}))
         ([query opts] (run-rank query opts))))
     'search-eval
     (fn
       ([questions] (search-eval-in-db (current-db) questions {}))
       ([questions opts] (search-eval-in-db (current-db) questions (or opts {}))))

     'search-terms
     (fn
       ([query] (search-terms-in-db (current-db) query {}))
       ([query opts] (search-terms-in-db (current-db) query (or opts {}))))
     ;; ---- end graph analysis and text links
     }))
