(ns kimun.declare.propositions
  "Asking the propositions of declaration files (docs/v2/drafts/diseno-evaluar.md
   §9, cut 3b): to ask is to walk relations (nucleus 1.1). Pure: it receives the
   propositions that `kimun.lib.declare.declare` produces (of one or several files)
   and, where needed, the list of the project's file paths, and returns data;
   it touches no disk and no git.

   It never interprets the NAME of a relation: `isa`, `anchors` and the rest are
   names each project defines, and nothing here knows which one is \"the class
   one\". Relations come back as written (`:r`, an opaque string).

   Hierarchy of terms: the dots of a name are hierarchy, `UI.view.dashboard` is
   also `UI.view` and `UI`. A node is one of the tagged forms of the evaluator:
   `{:term s}`, `{:proposition id}`, `{:anchor {:path :locator}}`, `{:files
   pattern}`, `{:generated {:path p}}` or a scalar literal."
  (:require [clojure.string :as str]
            [kimun.graph.interface.hierarchy :as hierarchy]
            [kimun.declare.include :as include]))

(defn ancestors-of
  "The ancestors of term `t` by dots, nearest first: `UI.view.dashboard` →
   `[\"UI.view\" \"UI\"]`. A name without dots, or whose pieces are empty
   (`a..b`, a leading or trailing dot), has none beyond the non-empty prefixes."
  [t]
  (hierarchy/ancestors hierarchy/empty-index (str t)))

(defn- term-of [node] (when (and (map? node) (contains? node :term)) (:term node)))

(defn- sides
  "`[[side node]…]` of a proposition."
  [p] [[:a (:a p)] [:b (:b p)]])

(defn terms
  "Every term written in `props`, sorted by name:
   `[{:term s :count n :ancestors [s…] :implicit bool}]`. `:count` is how many
   propositions name the term (once each, however many sides) and `:ancestors`
   its dotted ancestors, nearest first. An ancestor nobody wrote is listed too,
   with `:count` 0 and `:implicit true`; one somebody wrote is `:implicit false`."
  [props]
  (let [written (frequencies (mapcat (fn [p] (distinct (keep (comp term-of second) (sides p)))) props))
        all (into (set (keys written)) (mapcat ancestors-of) (keys written))]
    (vec (for [t (sort all)]
           {:term t :count (get written t 0) :ancestors (ancestors-of t)
            :implicit (not (contains? written t))}))))

(defn- matches-term?
  "Whether the term `t` is `target`, or (unless `exact`) a descendant of it."
  [target exact t]
  (hierarchy/descends? hierarchy/empty-index target (boolean exact) t))

(defn- about-proposition
  "Queries `props` for proposition `prop-id` and all propositions referencing it."
  [props prop-id]
  (let [record (first (filter #(= prop-id (:id %)) props))
        refs (vec (for [p props
                        [side node] (sides p)
                        :when (and (map? node) (= prop-id (:proposition node)))]
                    {:via :proposition
                     :proposition p
                     :side side
                     :about prop-id
                     :other (if (= side :a) (:b p) (:a p))}))]
    {:proposition prop-id
     :levels 1
     :proposition-record record
     :target-proposition record
     :results refs}))

(defn about
  "What is known of the term `target` (or proposition ID via `{:proposition id}`
   or opts `:proposition`): `{:term :exact :levels 1 :results [row…]}`.
   A row is `{:via :term :proposition p :side :a|:b :matched t :other node}`: the
   proposition names a term that is `target` or, unless `:exact true`, a more
   specific one (`UI.view` includes `UI.view.dashboard`); `:side` is where it
   appears, `:matched` the term as written and `:other` what is on the opposite
   side. A proposition naming the term on both sides gives one row per side.
   After those come the rows `{:via :proposition :proposition p :side :a|:b
   :about id :other node}`: the propositions that have, as a term, a proposition
   already in the result (`:about` is its id). ONE level only (`:levels 1`):
   propositions about those are not followed. A proposition already in the
   result by its terms is not repeated."
  ([props target] (about props target {}))
  ([props target {:keys [exact proposition]}]
   (if-let [prop-id (cond
                      (and (map? target) (contains? target :proposition)) (str (:proposition target))
                      (string? proposition) proposition
                      (true? proposition) (str target)
                      :else nil)]
     (about-proposition props prop-id)
     (let [target (str target)
           direct (vec (for [p props
                             [side node] (sides p)
                             :let [t (term-of node)]
                             :when (and t (matches-term? target (boolean exact) t))]
                         {:via :term :proposition p :side side :matched t
                          :other (if (= side :a) (:b p) (:a p))}))
           ids (set (map (comp :id :proposition) direct))
           via (vec (for [p props
                          :when (not (contains? ids (:id p)))
                          [side node] (sides p)
                          :let [id (when (map? node) (:proposition node))]
                          :when (contains? ids id)]
                      {:via :proposition :proposition p :side side :about id
                       :other (if (= side :a) (:b p) (:a p))}))]
       {:term target :exact (boolean exact) :levels 1 :results (into direct via)}))))

(defn- clean-path [p] (str/replace (include/normalize-path p) #"^(\./)+" ""))

(defn about-path
  "What is known of the file `path` (relative to the project, never opened):
   `{:path p :results [row…]}`. A row is `{:via :anchor :proposition p :side
   :other node}` when the proposition has an `(at …)` anchor whose `:path` is
   `path` (`:locator` says where inside it), or `{:via :files :pattern s
   :proposition p :side :other node}` when it has a `(files pattern)` node whose
   pattern matches `path` (`*` stays inside a segment, `**` crosses them), or
   `{:via :generated :proposition p :side :other node}` when it has a `{:generated {:path
   path}}` node (a file materialized from the propositions, `diseno-generar.md`). After those,
   the rows `{:via :source :proposition p}` of the propositions a reader read FROM that file (its
   `:sources`, `diseno-leer.md`): they say what the file says, not what is known about it. `:other`
   is what is on the opposite side: so \"of which classes is this file?\" is answered
   without anything declared per file. Several patterns reaching the same file give
   several rows."
  [props path]
  (let [path (clean-path path)]
    {:path path
     :results (into (vec (for [p props
                         [side node] (sides p)
                         :let [other (if (= side :a) (:b p) (:a p))
                               a (when (map? node) (:anchor node))
                               pat (when (map? node) (:files node))
                               g (when (map? node) (:generated node))]
                         row [(when (and a (= path (clean-path (:path a))))
                                {:via :anchor :proposition p :side side :locator (:locator a) :other other})
                              (when (and g (= path (clean-path (:path g))))
                                {:via :generated :proposition p :side side :other other})
                              (when (and (string? pat) (re-matches (include/compile-glob (clean-path pat)) path))
                                {:via :files :pattern pat :proposition p :side side :other other})]
                         :when row]
                     row))
                    (for [p props
                          :when (some #(= path (clean-path (:path %))) (:sources p))]
                      {:via :source :proposition p}))}))

(defn members
  "The paths of `paths` that the pattern of a `{:files pattern}` node matches, sorted
   and without repeats. The expansion is made when asked, never stored."
  [pattern paths]
  (let [rx (include/compile-glob (clean-path pattern))]
    (vec (sort (distinct (filter #(re-matches rx %) (map clean-path paths)))))))
