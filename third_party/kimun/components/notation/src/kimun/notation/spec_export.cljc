(ns kimun.notation.spec-export
  "Export of a drawn view to a specIR spec YAML
   (docs/v2/drafts/diseno-vistas-y-grafo.md §3.4): kimun does not reimplement
   the PlantUML, Mermaid, BPMN or D2 renderers, it writes the spec that
   specIR and sldb render, valid for `sldb notations validate`.

   The input is the output of `kimun.notation.notation/resolve-view` (the
   contract's §11). Four notations map to a spec type: `statechart` ->
   `state`, `uml-class` -> `class`, `component` -> `component` and
   `activity` -> `activity`; any other is `:export/unsupported`. The shapes
   follow sldb's `models/notation/diagram_specs`: `{id title type version
   data}` with `version` the string \"1\". The id of a node in the spec is its
   ref with every non-alphanumeric character turned into `_` (a leading `_`
   when it would start with a digit, as class identifiers require), and
   `_2`, `_3`… on collisions in node order. Nest links (containment) become
   `contains` in `state` and `component` and are dropped in `class` and
   `activity`. The YAML is block style with every scalar double-quoted, so a
   key such as `on` or a value such as `yes` stays a string."
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.base.interface.ref :as ref]))

(def spec-types
  "Notation id -> specIR spec type, for the notations that export."
  {"statechart" "state" "uml-class" "class" "component" "component" "activity" "activity"})

(def default-id
  "The spec id when the view is not a declared view (or its name sanitizes
   to nothing)."
  "kimun-view")

(def spec-version
  "The `version` of every exported spec (sldb requires a string)."
  "1")

(defn spec-type
  "The specIR type notation `nid` exports to; raises `:export/unsupported`
   with data `{:notation nid}` when it has none."
  [nid]
  (or (get spec-types (str nid))
      (err/raise :export/unsupported
                 (str "notation `" nid "` has no specIR spec type; exportable: "
                      (str/join ", " (sort (keys spec-types))))
                 {:notation (str nid)})))

(defn spec-id
  "The spec id of view name `view-name`: lower case, every character outside
   `[a-z0-9-]` turned into `-`, repeated `-` collapsed and the ends trimmed;
   `default-id` when nil or nothing is left."
  [view-name]
  (let [s (-> (str/lower-case (str view-name))
              (str/replace #"[^a-z0-9-]" "-")
              (str/replace #"-+" "-")
              (str/replace #"^-|-$" ""))]
    (if (str/blank? s) default-id s)))

(defn node-ids
  "`{ref spec-id}` for `refs` in order: each ref with every non-alphanumeric
   character turned into `_` (prefixed with `_` when it starts with a digit);
   a later ref whose id is taken gets `_2`, `_3`…"
  [refs]
  (loop [[r & more :as rs] (seq refs) taken #{} acc {}]
    (if-not rs
      acc
      (let [base (cond-> (str/replace (str r) #"[^A-Za-z0-9]" "_")
                   (re-find #"^[0-9]" (str r)) (->> (str "_")))
            sid (if (contains? taken base)
                  (first (remove taken (map #(str base "_" %) (iterate inc 2))))
                  base)]
        (recur more (conj taken sid) (assoc acc r sid))))))

;; ---------------------------------------------------------------------------
;; YAML

(def ^:private key-order
  "Known keys first, in this order; the rest (node ids) alphabetically."
  (into {} (map-indexed (fn [i k] [k i]))
        ["id" "title" "type" "version" "data"
         "entity" "initial" "start" "end" "direction"
         "states" "classes" "nodes" "steps" "transitions" "relations" "edges"
         "label" "kind" "from" "to" "on" "relation" "next" "branches" "contains"]))

(defn- ordered-entries [m]
  (sort-by (fn [[k _]] [(get key-order (str k) Long/MAX_VALUE) (str k)]) m))

(defn- scalar [v]
  (cond (nil? v) "null"
        (boolean? v) (str v)
        (number? v) (str v)
        :else (json/generate-string (str v))))

(defn- yaml-lines
  "Block-style YAML lines of `v` at `indent` spaces."
  [v indent]
  (let [pad (apply str (repeat indent " "))]
    (cond
      (map? v)
      (mapcat (fn [[k x]]
                (cond
                  (and (coll? x) (empty? x)) [(str pad (scalar k) ": " (if (map? x) "{}" "[]"))]
                  (map? x) (cons (str pad (scalar k) ":") (yaml-lines x (+ indent 2)))
                  (sequential? x) (cons (str pad (scalar k) ":") (yaml-lines x (+ indent 2)))
                  :else [(str pad (scalar k) ": " (scalar x))]))
              (ordered-entries v))

      (sequential? v)
      (mapcat (fn [item]
                (if (and (coll? item) (seq item))
                  (let [[head & tail] (yaml-lines item (+ indent 2))]
                    (cons (str pad "- " (subs head (+ indent 2))) tail))
                  [(str pad "- " (if (coll? item) (if (map? item) "{}" "[]") (scalar item)))]))
              v)

      :else [(str pad (scalar v))])))

(defn ->yaml
  "The YAML text of spec map `m` (string keys), ending in a newline."
  [m]
  (str (str/join "\n" (yaml-lines m 0)) "\n"))

;; ---------------------------------------------------------------------------
;; Mapping

(defn- suffix
  "What follows `<notation>.` in glyph or link id `x`."
  [nid x]
  (let [x (str x) p (str nid ".")]
    (if (str/starts-with? x p) (subs x (count p)) x)))

(defn- nest? [l] (= "nest" (:draw l)))

(defn- label-of [n]
  (let [l (str/trim (str (:label n "")))]
    (if (str/blank? l) (str (or (not-empty (str (:title n ""))) (:id n))) l)))

(defn- canonical [s]
  (err/rescue (fn [_] s) (ref/render (ref/parse s))))

(defn- contains-map
  "`{parent-spec-id [child-spec-id …]}` from the nest links of `r`."
  [r ids]
  (reduce (fn [acc l]
            (if (and (ids (:source l)) (ids (:target l)))
              (update acc (ids (:source l)) (fnil conj []) (ids (:target l)))
              acc))
          {} (filter nest? (:links r))))

(defn- lines-of
  "The non-nest links of `r` whose two ends are nodes."
  [r ids]
  (filter #(and (not (nest? %)) (ids (:source %)) (ids (:target %))) (:links r)))

(defn- first-root
  "The spec id of `focus` when it is a node, else of the first node no line
   enters, else of the first node."
  [r ids lines focus]
  (let [entered (set (map :target lines))]
    (ids (or (when (and focus (ids focus)) focus)
             (first (remove entered (map :id (:nodes r))))
             (:id (first (:nodes r)))))))

(defn- top-level
  "`sid` or its outermost container, in `kids` (`{parent [child …]}`).

   A state diagram declares one initial, the diagram's, so it must be a state of the first
   level: a contained initial would leave its own region and the one above it without one.
   That is `sldb`'s committed rule (`notations validate`, `validate_state.py`:
   «Initial state '…' is contained by '…': each region has a single initial and the diagram
   initial must be a top-level state»), so the export climbs from the focus to the ancestor
   that rule accepts."
  [kids sid]
  (loop [cur sid seen #{}]
    (if (or (nil? cur) (contains? seen cur))
      sid
      (if-let [parent (some (fn [[p cs]] (when (some #{cur} cs) p)) kids)]
        (recur parent (conj seen cur))
        cur))))

(defn- state-data [r ids title focus]
  (let [kids (contains-map r ids)
        lines (lines-of r ids)]
    {"entity" title
     "initial" (top-level kids (first-root r ids lines focus))
     "states" (vec (for [n (:nodes r) :let [sid (ids (:id n))]]
                     (cond-> {"id" sid "label" (label-of n)}
                       (seq (kids sid)) (assoc "contains" (kids sid)))))
     "transitions" (vec (for [l lines]
                          {"from" (ids (:source l)) "to" (ids (:target l)) "on" (str (:relation_type l))}))}))

(defn- component-data [r ids]
  (let [nid (:notation r)
        kids (contains-map r ids)]
    {"nodes" (into {} (for [n (:nodes r) :let [sid (ids (:id n)) g (suffix nid (:glyph n))]]
                        [sid (cond-> {"label" (label-of n)
                                      "kind" (if (#{"boundary" "entry"} g) g "core")}
                               (seq (kids sid)) (assoc "contains" (kids sid)))]))
     "edges" (vec (for [l (lines-of r ids)]
                    {"from" (ids (:source l)) "to" (ids (:target l)) "relation" (str (:relation_type l))}))}))

(def ^:private class-kinds #{"class" "interface" "abstract" "record" "protocol" "enum"})
(def ^:private class-relations #{"inheritance" "realization" "composition" "aggregation" "association" "dependency"})

(defn- class-label
  "`s` without the characters a class `Label` forbids (newlines, braces,
   backslash, double quote); nil when nothing is left."
  [s]
  (not-empty (str/trim (str/replace (str s) #"[\r\n{}\\\"]+" " "))))

(defn- reaches?
  "True when `to` reaches `from` through `parents` (adding `from -> to`
   would close a cycle)."
  [parents from to]
  (loop [seen #{} [x & more :as todo] [to]]
    (cond (empty? todo) false
          (= x from) true
          (seen x) (recur seen more)
          :else (recur (conj seen x) (concat more (get parents x))))))

(defn- class-data [r ids]
  (let [nid (:notation r)
        kinds (into {} (for [n (:nodes r) :let [g (suffix nid (:glyph n))]]
                         [(ids (:id n)) (if (class-kinds g) g "class")]))
        rels (:rels
              (reduce (fn [{:keys [parents] :as acc} l]
                        (let [from (ids (:source l)) to (ids (:target l))
                              rt (str (:relation_type l))
                              k (let [k (suffix nid (:link l))] (if (class-relations k) k "association"))
                              k (cond
                                  (and (#{"inheritance" "realization"} k)
                                       (or (= from to) (reaches? parents from to))) "association"
                                  (and (= "realization" k) (not (#{"interface" "protocol"} (kinds to)))) "dependency"
                                  :else k)
                              label (when (not= rt k) (class-label rt))]
                          (cond-> (update acc :rels conj (cond-> {"from" from "to" to "relation" k}
                                                           label (assoc "label" label)))
                            (#{"inheritance" "realization"} k) (update-in [:parents from] (fnil conj []) to))))
                      {:parents {} :rels []}
                      (lines-of r ids)))]
    {"classes" (into {} (for [n (:nodes r) :let [sid (ids (:id n))]]
                          [sid (cond-> {"kind" (kinds sid)}
                                 (class-label (label-of n)) (assoc "label" (class-label (label-of n))))]))
     "relations" rels}))

(defn- activity-data [r ids focus]
  (let [nid (:notation r)
        lines (lines-of r ids)
        by-source (group-by :source lines)
        end (first (remove (set (vals ids)) (cons "end" (map #(str "end_" %) (iterate inc 2)))))
        step (fn [n]
               (let [outs (by-source (:id n))
                     g (suffix nid (:glyph n))
                     nexts (filter #(= "next" (suffix nid (:link %))) outs)
                     nxt (first nexts)
                     branching (remove #{nxt} outs)
                     branches (:m (reduce (fn [{:keys [m]} l]
                                            (let [k (str (:relation_type l))
                                                  k (first (remove #(contains? m %) (cons k (map #(str k " " %) (iterate inc 2)))))]
                                              {:m (assoc m k (ids (:target l)))}))
                                          {:m {}} branching))]
                 (cond-> {"label" (label-of n)
                          "kind" (cond (seq branches) "decision"
                                       (#{"decision" "merge"} g) g
                                       :else "action")}
                   nxt (assoc "next" (ids (:target nxt)))
                   (empty? outs) (assoc "next" end)
                   (seq branches) (assoc "branches" branches))))]
    {"start" (first-root r ids lines focus)
     "steps" (into {} (for [n (:nodes r)] [(ids (:id n)) (step n)]))
     "end" end}))

(defn view->spec
  "The specIR spec (a map with string keys) of `r`, a view drawn by
   `kimun.notation.notation/resolve-view`. `opts`: `:view` the declared view
   name (default: `(:spec r)` when it is a string), `:doc` its docstring and
   `:focus` the focus ref (default: the `:focus` of `(:spec r)`). The id is
   `(spec-id view)`; the title is the doc, else the label of the focus node,
   else the id. Raises `:export/unsupported` for a notation without a spec
   type and `:export/empty` for a view without nodes."
  ([r] (view->spec r {}))
  ([r {:keys [view doc focus]}]
   (let [type (spec-type (:notation r))
         view (or view (when (string? (:spec r)) (:spec r)))
         focus (some-> (or focus (when (map? (:spec r)) (:focus (:spec r)))) str canonical)
         _ (when (empty? (:nodes r))
             (err/raise :export/empty "the view has no nodes to export" {:notation (:notation r)}))
         ids (node-ids (map :id (:nodes r)))
         id (spec-id view)
         focus-node (first (filter #(= focus (:id %)) (:nodes r)))
         title (or (not-empty (str/trim (str doc)))
                   (when focus-node (label-of focus-node))
                   id)]
     {"id" id
      "title" title
      "type" type
      "version" spec-version
      "data" (case type
               "state" (state-data r ids title focus)
               "component" (component-data r ids)
               "class" (class-data r ids)
               "activity" (activity-data r ids focus))})))

(defn view->yaml
  "The specIR spec YAML of drawn view `r` (see `view->spec`)."
  ([r] (view->yaml r {}))
  ([r opts] (->yaml (view->spec r opts))))

;; ---------------------------------------------------------------------------
;; The way back (docs/v2/principios.md, principle 2)

(defn- branch-of?
  "True when spec relation `s` names view relation `rt`: the same, or `rt`
   with the ` 2`, ` 3`… an activity adds to a repeated branch key."
  [rt s]
  (or (= rt s)
      (and (> (count s) (count rt))
           (= (str rt " ") (subs s 0 (inc (count rt))))
           (boolean (re-matches #"[0-9]+" (subs s (inc (count rt))))))))

(defn lost
  "What drawn view `r` has that the spec read back as `back` (`{:nodes
   #{spec-id} :edges #{[from relation to]}}`, as
   `kimun.notation.spec-read/read-spec` answers) does not: `{:nodes [view-id
   …] :edges [[source relation target] …]}` in view order. Nodes match by the
   spec id `node-ids` gives them; a link (nest links included, as
   `contains`) matches a pair with the spec ids of its two ends and its
   `:relation_type`, source to target."
  [r back]
  (let [ids (node-ids (map :id (:nodes r)))
        spec-nodes (set (:nodes back))
        by-ends (group-by (fn [[from _ to]] [from to]) (:edges back))]
    {:nodes (vec (for [n (:nodes r) :when (not (contains? spec-nodes (ids (:id n))))] (:id n)))
     :edges (vec (for [l (:links r)
                       :let [rt (str (:relation_type l))
                             pairs (get by-ends [(ids (:source l)) (ids (:target l))])]
                       :when (not (some (fn [[_ s _]] (branch-of? rt (str s))) pairs))]
                   [(:source l) (str (:relation l)) (:target l)]))}))

(defn export-check
  "Exports drawn view `r` (`view->yaml` with `opts`), reads the YAML back
   with `read-spec` (`kimun.notation.spec-read/read-spec`, injected: this
   ring does not read YAML) and answers `{:yaml :projection {:rules
   :conserves :check :roundtrip :lost {:nodes :edges}}}` plus the uniform
   Ring 3 keys `:data`, `:lost`, `:looked`, and `:empty-reason`.
   `:conserves` is always `:part`: the spec keeps nodes and relations, not
   styles, markers nor notes, even when `:lost` is empty."
  [r opts read-spec]
  (let [yaml (view->yaml r opts)
        back (read-spec yaml)
        gone (lost r back)
        ncount (count (:nodes r))
        lcount (count (:links r))]
    {:yaml yaml
     :data yaml
     :lost gone
     :looked {:notation (:notation r) :nodes ncount :links lcount}
     :empty-reason (when (zero? ncount) "sin-nodos")
     :projection {:rules (str "specIR " (spec-type (:notation r)) " desde la notación " (:notation r))
                  :conserves :part
                  :check :roundtrip
                  :lost gone}}))

(defn project-spec
  "Uniform Ring 3 SpecIR projection of drawn view `r` (handles empty views with
   `:empty-reason \"sin-nodos\"` rather than raising `:export/empty`)."
  [r opts read-spec]
  (let [ncount (count (:nodes r))
        lcount (count (:links r))
        nid (:notation r)]
    (if (zero? ncount)
      {:data nil
       :projection {:id 'kimun/spec-export
                    :rules (str "specIR " (spec-type nid) " desde la notación " nid)
                    :conserves :part
                    :check :roundtrip
                    :lost {:nodes [] :edges []}}
       :lost {:nodes [] :edges []}
       :looked {:notation nid :nodes 0 :links lcount}
       :empty-reason "sin-nodos"}
      (let [{:keys [yaml projection lost looked empty-reason]} (export-check r opts read-spec)]
        {:data yaml
         :projection (assoc projection :id 'kimun/spec-export)
         :lost lost
         :looked looked
         :empty-reason empty-reason}))))

(def projection-descriptor
  "Ring 3 executable projection descriptor for `kimun.notation.spec-export`."
  {:id 'kimun/spec-export
   :requires-ontologies []
   :rules "SpecIR YAML export from drawn notation view (`statechart`, `uml-class`, `component`, `activity`)"
   :keeps [:nodes :edges :direction :title]
   :project (fn [db {:keys [view notation drawn read-spec]}]
              (let [nid (or notation "statechart")
                    r (or drawn
                          {:notation nid
                           :spec (or view {:hierarchy "UI"})
                           :nodes (vec (for [n (distinct (mapcat (fn [p] [(:a p) (:b p)]) (:propositions db)))
                                             :when (and (map? n) (:term n))]
                                         {:id (:term n) :label (:term n) :kind "term"}))
                           :links (vec (for [p (:propositions db)
                                             :when (and (map? (:a p)) (:term (:a p))
                                                        (map? (:b p)) (:term (:b p)))]
                                         {:source (get-in p [:a :term])
                                          :target (get-in p [:b :term])
                                          :relation (:r p)
                                          :relation_type (:r p)}))})]
                (project-spec r (when (string? view) {:view view}) read-spec)))
   :read-back (fn [_db out {:keys [read-spec]}]
                (when (and read-spec (:data out))
                  (read-spec (:data out))))
   :check-roundtrip (fn [_db out {:keys [read-spec]}]
                      (if (or (nil? (:data out)) (nil? read-spec))
                        {:ok true :lost (:lost out)}
                        (let [back (read-spec (:data out))]
                          {:ok (and (map? back) (contains? back :nodes))
                           :lost (:lost out)})))})
