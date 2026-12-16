(ns kimun.views.views
  "Views as queries over the graph of a `kimun.kernel.graph.db`
   (docs/v2/drafts/diseno-vistas-y-grafo.md §3.2-3.3). A view spec chooses
   its nodes with exactly one of:

   - `{:focus ref :depth n :direction :out|:in|:both}`: the neighbourhood of
     a reference within `n` hops (default 1, both directions). A `doc:<path>`
     focus stands for the marking of that document: the anchor nodes whose
     path is exactly `<path>` are all at distance 0 (none: an empty answer);
   - `{:query datalog}`: the values of a kernel Datalog query that are node
     ids of the graph (the raw result goes in `:rows`);
   - `{:hierarchy prefix}`: every term named `prefix` or `prefix.…`.

   Around a focus, `:edges` chooses the edges: `\"tree\"` (the default) keeps
   only the traversal edges, those whose ends lie at consecutive distances
   from the focus, and counts the rest in `:hidden-edges`; `\"all\"` keeps
   every edge between kept nodes. Query and hierarchy views keep them all.

   `:relations` and `:types` (lists of strings) filter edges and nodes; a
   filter `a.b` accepts `a.b` and `a.b.c`. A relation filter without `/` is
   compared with the name of the relation after its namespace. `:limit`
   (default `default-limit`) caps the nodes, closest to the focus first and
   then by id. `view-data` answers JSON-friendly data: typed nodes, each with
   its `:parent` in the dotted hierarchy of its own name (a term) or of its
   first bound type in alphabetical order; edges with the dotted ancestors of
   their relation name; and the groups that stand for hierarchy levels that
   are not nodes of the result.

   Who said it (docs/v2/principios.md, principle 6 and «Nombres con puntos»):
   an edge carries the `:how` (a string) and `:by` of its proposition; what
   comes from dotted names is calculated, never declared, so a node whose
   `:parent` is the dotted ancestor of its name has `:parent-how
   \"calculated\"`, every group has `:how \"calculated\"` and an edge with
   `:relation-ancestors` has `:ancestors-how \"calculated\"`."
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [kimun.views.model :as m]
            [kimun.query.interface.datalog :as datalog]
            [kimun.graph.interface.db :as db]
            [kimun.base.interface.err :as err]
            [kimun.base.interface.ref :as ref]
            [kimun.graph.interface.hierarchy :as hierarchy]
            [kimun.views.graph :as graph-db]))

(def default-limit
  "How many nodes a view returns when its spec has no `:limit`."
  200)

(defn relation-name
  "The name of relation `r` after its namespace: `\"ctx/a.b\"` -> `\"a.b\"`."
  [r]
  (let [r (str r)
        i (str/last-index-of r "/")]
    (if i (subs r (inc i)) r)))

(defn relation-ancestors
  "Dotted ancestors of the name of relation `r`, nearest first:
   `\"ctx/x.y.z\"` -> `[\"x.y\" \"x\"]`."
  ([r] (relation-ancestors hierarchy/empty-index r))
  ([hidx r]
   (hierarchy/ancestors hidx (relation-name r))))

(defn relation-matches?
  "True when `filters` is empty or relation `r` is one of them or a descendant
   under `hidx`; a filter with `/` is compared with the qualified name, one
   without it with the name after the namespace."
  ([filters r] (relation-matches? hierarchy/empty-index filters r))
  ([hidx filters r]
   (or (empty? filters)
       (boolean (some (fn [f]
                        (hierarchy/descends? hidx f false (if (str/includes? f "/") r (relation-name r))))
                      filters)))))

(defn- node-types
  "Sorted bound type names of graph node `attrs`."
  [attrs]
  (vec (sort (get-in attrs [:facets :types]))))

(defn- types-match?
  "True when `filters` is empty or some bound type of `attrs` matches one under `hidx`."
  [hidx filters attrs]
  (or (empty? filters)
      (boolean (some (fn [t] (some #(hierarchy/descends? hidx % false t) filters))
                     (node-types attrs)))))

(defn- lookup
  "The declared view named `view-name` of `db`, or `:view/unknown`."
  [db view-name]
  (or (get-in db [:views view-name])
      (err/raise :view/unknown (str "no view named `" view-name "` is declared")
                 {:view view-name})))

(defn- read-query
  "The Datalog query of a spec: `q` itself, or `q` read as EDN text."
  [spec]
  (let [q (:query spec)]
    (if (string? q)
      (err/rescue-any (fn [e] (err/raise :view/invalid (str "invalid view spec: :query is not EDN: " (ex-message e))
                                         {:spec spec}))
                      (edn/read-string q))
      q)))

(defn- walk
  "`{id distance}` of the nodes of `g` within `depth` hops of the `seeds`
   (all at distance 0) following `direction` over edges whose relation passes
   `rel-ok?`, entering only nodes that pass `node-ok?` (the seeds always
   enter)."
  [g seeds depth direction rel-ok? node-ok?]
  (let [adj (m/adjacency g)
        outs? (contains? #{:out :both} direction)
        ins? (contains? #{:in :both} direction)]
    (loop [frontier (vec seeds) dist (zipmap seeds (repeat 0)) level 0]
      (if (or (empty? frontier) (>= level depth))
        dist
        (let [fresh (->> (for [id frontier
                               [e other] (concat (when outs? (map (juxt identity :to) (get-in adj [:out id])))
                                                 (when ins? (map (juxt identity :from) (get-in adj [:in id]))))
                               :when (and (rel-ok? (:type e))
                                          (not (contains? dist other))
                                          (contains? (:nodes g) other)
                                          (node-ok? other))]
                           other)
                         distinct
                         sort
                         vec)]
          (recur fresh (into dist (map #(vector % (inc level))) fresh) (inc level)))))))

(defn- scalars
  "Every non-collection value inside `x`, depth first."
  [x]
  (remove coll? (tree-seq coll? seq x)))

(defn- json-rows
  "The raw query result `rows` with tuples as vectors, sorted when a collection."
  [rows]
  (if (coll? rows)
    (vec (sort-by pr-str (map #(if (coll? %) (vec %) %) rows)))
    rows))

(def ^:private origin-of
  "Where the thing a graph node kind names lives (as `resolve-ref`)."
  {"term" :own "proposition" :own "literal" :own
   "anchor" :source "files" :source "generated" :generated})

(defn- parent-name
  "The hierarchy name a node hangs from: the nearest ancestor of a term's own
   name under `hidx`, otherwise the first bound type in alphabetical order."
  [hidx attrs]
  (if (= "term" (:type attrs))
    (first (hierarchy/ancestors hidx (get-in attrs [:semantics :term])))
    (first (node-types attrs))))

(defn- place
  "`[parent-id group-prefix-or-nil]` of hierarchy name `pname` among the kept
   node ids `kept`: the term node when kept, else the group `group:<pname>`."
  [kept pname]
  (when pname
    (let [tid (ref/render {:kind :term :name pname})]
      (if (contains? kept tid)
        [tid nil]
        [(str "group:" pname) pname]))))

(defn- groups-for
  "The groups `{:id :label :parent :how}` for the prefixes `pending` and every
   ancestor group they need under `hidx`, sorted by id."
  [hidx kept pending]
  (loop [pending (set pending) done {}]
    (if-let [p (first pending)]
      (let [[pid gp] (place kept (first (hierarchy/ancestors hidx p)))]
        (recur (cond-> (disj pending p)
                 (and gp (not (contains? done gp))) (conj gp))
               (assoc done p {:id (str "group:" p)
                              :label (last (str/split p #"\."))
                              :parent pid
                              :how "calculated"})))
      (vec (sort-by :id (vals done))))))

(defn- dotted-parent?
  "True when the parent of graph node `attrs` comes from the hierarchy of its own
   name (a term with an ancestor under `hidx`), not from a bound type."
  [hidx attrs]
  (boolean (and (= "term" (:type attrs))
                (seq (hierarchy/ancestors hidx (get-in attrs [:semantics :term]))))))

(defn- node-entry
  "The JSON-friendly node of `id` with graph `attrs` and parent `pid`; a parent
   taken from the hierarchy of the name is marked `:parent-how \"calculated\"`."
  [hidx id attrs pid]
  {:id id
   :parent-how (when (and pid (dotted-parent? hidx attrs)) "calculated")
   :kind (:type attrs)
   :label (if (= "literal" (:type attrs))
            (str (get-in attrs [:semantics :value]))
            (ref/label (ref/parse id)))
   :types (node-types attrs)
   :parent pid
   :origin (get origin-of (:type attrs) :own)})

(defn- edge-entry
  "The JSON-friendly edge of graph edge `e`, with the `:how` (as a string) and
   `:by` of its proposition and, when its relation name has ancestors under
   `hidx`, `:ancestors-how \"calculated\"`."
  [hidx e]
  (let [ancestors (relation-ancestors hidx (:type e))
        how (get-in e [:metadata :how])]
    (cond-> {:id (get-in e [:metadata :id])
             :source (:from e)
             :target (:to e)
             :relation (:type e)
             :relation-ancestors ancestors
             :context (get-in e [:metadata :context])
             :how (some-> how name)
             :by (get-in e [:metadata :by])}
      (seq ancestors) (assoc :ancestors-how "calculated"))))

(defn- anchored-in
  "The sorted ids of the anchor nodes among `nodes` whose path is exactly `path`."
  [nodes path]
  (->> nodes
       (filter (fn [[_ a]] (and (= "anchor" (:type a)) (= path (get-in a [:semantics :path])))))
       (map key)
       sort
       vec))

(defn- candidates
  "`{:ordered [id …] :rows rows?}`: the node ids a valid `spec` chooses in
   graph `g` of `db`, in truncation order."
  [hidx db g spec]
  (let [nodes (:nodes g)
        rels (vec (:relations spec))
        tys (vec (:types spec))
        node-ok? (fn [id] (types-match? hidx tys (get nodes id)))]
    (cond
      (contains? spec :focus)
      (let [r (ref/parse (:focus spec))
            focus (ref/render r)
            seeds (if (= :doc (:kind r))
                    (anchored-in nodes (:path r))
                    (do (when-not (contains? nodes focus)
                          (err/raise :ref/unknown (str "reference " (pr-str focus) " is not a node of the graph")
                                     {:ref focus}))
                        [focus]))
            dist (walk g seeds (or (:depth spec) 1) (keyword (name (or (:direction spec) :both)))
                       #(relation-matches? hidx rels %) node-ok?)]
        {:ordered (mapv key (sort-by (juxt val key) dist)) :dist dist :seeds seeds})

      (contains? spec :query)
      (let [rows (datalog/datalog-q db (read-query spec))
            ids (->> (scalars rows)
                     (filter #(and (string? %) (contains? nodes %)))
                     (filter node-ok?)
                     distinct sort vec)]
        {:ordered ids :rows (json-rows rows)})

      :else
      (let [prefix (:hierarchy spec)]
        {:ordered (->> nodes
                       (filter (fn [[_ a]] (and (= "term" (:type a))
                                                (hierarchy/descends? hidx prefix false (get-in a [:semantics :term])))))
                       (map key)
                       (filter node-ok?)
                       sort vec)}))))

(defn- traversal-edge?
  "True when edge `e` joins nodes at consecutive distances in `dist`."
  [dist e]
  (= 1 (abs (- (get dist (:from e)) (get dist (:to e))))))

(defn- looked
  "What a view looked at (docs/v2/principios.md, principle 8): `{:mode
   \"focus\"|\"query\"|\"hierarchy\" :limit :truncated}`, plus around a focus
   `:depth`, `:direction` (a string) and `:hidden-edges`. For a `doc:` focus
   that answers no nodes, `:empty-reason` says why when `exists?` (a
   function of a project path) can tell: `\"sin-marcado\"` (the file is
   there and nothing anchors in it) or `\"archivo-inexistente\"`."
  [spec {:keys [limit truncated hidden-edges nodes]} exists?]
  (let [mode (cond (contains? spec :focus) "focus" (contains? spec :query) "query" :else "hierarchy")
        r (when (= "focus" mode) (ref/parse (:focus spec)))
        empty-reason (when (and (= :doc (:kind r)) (empty? nodes) exists?)
                       (if (exists? (:path r)) "sin-marcado" "archivo-inexistente"))]
    (cond-> {:mode mode :limit limit :truncated truncated}
      (= "focus" mode) (assoc :depth (or (:depth spec) 1)
                              :direction (name (or (:direction spec) :both))
                              :hidden-edges hidden-edges)
      empty-reason (assoc :empty-reason empty-reason))))

(defn view-data
  "The subgraph a view chooses over `db`: `x` is a spec map, a declared view
   name or `{:view name}`. Returns `{:spec :nodes [{:id :kind :label :types
   :parent :origin}] :edges [{:id :source :target :relation
   :relation-ancestors :context}] :groups [{:id :label :parent :how}] :truncated
   bool}` (nodes also carry `:parent-how`, edges `:how`, `:by` and, with
   ancestors, `:ancestors-how`, groups `:how`), plus `:view` for a declared view, `:rows` for a query and, around a
   focus, `:hidden-edges` (how many edges between kept nodes `:edges \"tree\"`
   left out) and `:focus-nodes`, the kept nodes at distance 0 (the focus, or
   the anchors of a `doc:` focus). Raises
   `:view/invalid` on an invalid spec, `:view/unknown` on an undeclared view
   and `:ref/unknown` when the focus is not a node of the graph (a `doc:`
   focus is never unknown: a document without marking answers no nodes). `opts` may
   carry `:default-edges` (`\"tree\"` or `\"all\"`), the edge choice used
   around a focus when the spec does not set `:edges`: the graph explorer keeps
   `\"tree\"`, while drawing a notation asks for `\"all\"` because a diagram
   must not lose relations between nodes at the same distance. `opts` may
   also carry `:exists?`, a function of a project path that tells whether
   the file is there. It does not annotate certainty: the operation that
   answers a view (`kimun.ops.sdk`, `view-data`) adds `:certainty` to
   the nodes and to `:looked` (principle 7).

   Every answer says what it looked at in `:looked` (`looked`): the mode,
   the limit and whether it truncated; around a focus the depth, the
   direction and the hidden edges; for a `doc:` focus without nodes, with
   `:exists?`, the `:empty-reason`."
  ([db x] (view-data db x {}))
  ([db x {:keys [default-edges exists?] :or {default-edges "tree"}}]
  (let [view-name (cond (string? x) x
                        (and (map? x) (contains? x :view)) (str (:view x)))
        spec (db/check-view-spec (if view-name (:spec (lookup db view-name)) x))
        hidx (hierarchy/db-index db)
        g (graph-db/db->graph db)
        {:keys [ordered rows dist seeds]} (candidates hidx db g spec)
        limit (or (:limit spec) default-limit)
        kept-ids (vec (take limit ordered))
        kept (set kept-ids)
        placed (into {} (map (fn [id] [id (place kept (parent-name hidx (get-in g [:nodes id])))])) kept-ids)
        rels (vec (:relations spec))
        between (filter #(and (contains? kept (:from %)) (contains? kept (:to %))
                              (relation-matches? hidx rels (:type %)))
                        (:edges g))
        tree? (and dist (not= "all" (or (:edges spec) default-edges)))
        shown (if tree? (filter #(traversal-edge? dist %) between) between)
        hidden (when dist (- (count between) (count shown)))]
    (cond-> {:spec spec
             :looked (looked spec {:limit limit :truncated (> (count ordered) limit)
                                   :hidden-edges hidden :nodes kept-ids}
                             exists?)
             :nodes (vec (for [id (sort kept-ids)]
                           (node-entry hidx id (get-in g [:nodes id]) (first (get placed id)))))
             :edges (->> shown
                         (map #(edge-entry hidx %))
                         (sort-by (juxt :id :source :target))
                         vec)
             :groups (groups-for hidx kept (keep second (vals placed)))
             :truncated (> (count ordered) limit)}
      view-name (assoc :view view-name)
      dist (assoc :hidden-edges hidden
                  :focus-nodes (filterv kept seeds))
      (contains? spec :query) (assoc :rows rows)))))

(defn project-view
  "Projects `x` over `db` under the uniform Ring 3 envelope
   `{:data :projection :lost :looked :empty-reason}` without altering
   the legacy shape returned by `view-data`."
  ([db x] (project-view db x {}))
  ([db x opts]
   (let [vd (view-data db x opts)
         lost (cond-> []
                (pos? (or (:hidden-edges vd) 0))
                (conj {:what :hidden-edges :count (:hidden-edges vd)})
                (:truncated vd)
                (conj {:what :truncated :limit (get-in vd [:looked :limit])}))
         empty-r (or (get-in vd [:looked :empty-reason])
                     (when (empty? (:nodes vd)) "sin-nodos"))]
     {:data vd
      :projection {:id 'kimun/views
                   :rules "view-data selection over canonical Kernel DB (focus/query/hierarchy, limit, edge mode)"
                   :conserves :part
                   :check :roundtrip
                   :lost lost}
      :lost lost
      :looked (:looked vd)
      :empty-reason empty-r})))

(def projection-descriptor
  "Ring 3 executable projection descriptor for `kimun.lib.views.views`."
  {:id 'kimun/views
   :requires-ontologies []
   :rules "view-data selection over canonical Kernel DB"
   :keeps [:nodes :edges :groups :looked]
   :project (fn [db opts]
              (project-view db (or (:spec opts) {:hierarchy "UI"}) (dissoc (or opts {}) :spec)))
   :read-back (fn [_db out _opts]
                {:nodes (set (map :id (get-in out [:data :nodes])))
                 :edges (set (map (juxt :source :relation :target) (get-in out [:data :edges])))})
   :check-roundtrip (fn [db out opts]
                      (let [re (project-view db (or (:spec opts) {:hierarchy "UI"}) (dissoc (or opts {}) :spec))]
                        {:ok (= out re)
                         :lost (:lost out)}))})
