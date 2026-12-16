(ns kimun.cli.commands.graph
  "The `kimun graph` command group over the project's propositions: `data` (the node/link graph
   `GET /api/graph` serves, `{:nodes :edges :stats}`), `cycles`, `node`, `edges-from`,
   `edges-to`, `neighbors`, `descendants`, `parent`, `roots`, `path`, `order`, `components`,
   `similar`, `find` and `export` (the portable node-link, which `-o` writes inside the project).
   Read-only except `export -o`; all take the same live session `eval` takes (`--memory`,
   `--no-reading`)."
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [kimun.cli.args :as cli-args]
            [kimun.out.interface.out :as out]
            [kimun.ops.interface.stores :as ops-stores]))

(defn- positive-int
  "`raw` as a positive integer, or `cli/usage` naming `flag`."
  [flag raw]
  (let [n (cond
            (nil? raw) nil
            (integer? raw) (long raw)
            (string? raw) (try (Long/parseLong (str/trim raw)) (catch Exception _ nil)))]
    (when (some? raw)
      (when-not (and n (pos? n))
        (cli-args/usage! "graph" (str "invalid " flag " " (pr-str raw) "; expected a positive integer")
                         {:option flag :value raw})))
    n))

(defn- opts->
  "The SDK options of `--relation`, `--kind` and `--limit`, dropping the absent ones."
  [opts]
  (let [limit (positive-int "--limit" (:limit opts))
        relation (let [r (:relation opts)] (when (string? r) (let [t (str/trim r)] (when (seq t) t))))
        kind (let [k (:kind opts)] (when (string? k) (let [t (str/trim k)] (when (seq t) t))))]
    (cond-> {}
      relation (assoc :relation relation)
      kind (assoc :kind kind)
      limit (assoc :limit limit))))

(defn- no-args!
  "`cli/usage` when `sub` got positional arguments it does not take."
  [sub args]
  (when (seq args)
    (cli-args/usage! "graph" sub (str "`graph " sub "` takes no positional arguments")
                     {:args (vec args)})))

(defn- single-arg!
  "The only positional argument of `sub`, trimmed, or `cli/usage`: it needs one and takes just
   one (an extra one is a mistake, not something to ignore)."
  [sub args what]
  (let [arg (first args)]
    (when (next args)
      (cli-args/usage! "graph" sub (str "`graph " sub "` takes exactly one " what)
                       {:args (vec args)}))
    (when-not (and (string? arg) (not (str/blank? (str/trim arg))))
      (cli-args/usage! "graph" sub (str "`graph " sub "` needs " what) {:args (vec args)}))
    (str/trim arg)))

(defn data-cmd
  "`graph data [--relation R] [--kind K] [--limit N]`: the propositions as a
   node/link graph, the same `(graph-data …)` `GET /api/graph` returns."
  [args opts {:keys [cwd]}]
  (no-args! "data" args)
  (let [o (opts-> opts)
        sexpr (if (seq o) (list 'graph-data o) '(graph-data))
        [g] (ops-stores/eval-ro cwd sexpr)
        nodes (:nodes g)
        edges (:edges g)]
    (out/ok "graph data"
            {:data {:nodes nodes
                    :edges edges
                    :stats (or (:stats g) {:nodes (count nodes) :edges (count edges)})
                    :options o}})))

(defn cycles-cmd
  "`graph cycles [--relation R] [--limit N]`: the relations a declaration closes
   into a cycle, with the paths, as `(graph-cycles …)`."
  [args opts {:keys [cwd]}]
  (no-args! "cycles" args)
  (let [o (dissoc (opts-> opts) :kind)
        sexpr (if (seq o) (list 'graph-cycles o) '(graph-cycles))
        [c] (ops-stores/eval-ro cwd sexpr)]
    (out/ok "graph cycles" {:data c})))

(def ^:private traversal-limit
  "Edges read when a traversal walks the graph: `(graph-data …)` caps what it
   returns, and a traversal that walked a truncated graph would answer wrong."
  1000000)

(defn- walk-graph
  "`[nodes edges]` of the whole graph of the project: the same `(graph-data …)`
   `graph data` shows, read without the display cap."
  [cwd]
  (let [[g] (ops-stores/eval-ro cwd (list 'graph-data {:limit traversal-limit}))]
    [(or (:nodes g) []) (or (:edges g) [])]))

(defn- node-id
  "The ID argument of a traversal subcommand, or `cli/usage`."
  [sub args]
  (single-arg! sub args "node ID"))

(defn- edge->view
  "An edge as the traversal answers show it: the node at `side` and the rest."
  [edge side]
  (let [other (if (= side :from) (:target edge) (:source edge))]
    {:node other :relation (:relation edge) :context (:context edge) :at (:at edge)
     :proposition (:id edge)}))

(defn edges-from-cmd
  "`graph edges-from NODE`: the propositions whose subject is NODE, as
   `sldb.api.graph.edges_from` lists them, each with its object and relation."
  [args opts {:keys [cwd]}]
  (let [id (node-id "edges-from" args)
        [_ edges] (walk-graph cwd)
        hits (filter #(= id (:source %)) edges)]
    (out/ok "graph edges-from"
            {:data {:node id
                    :count (count hits)
                    :edges (mapv #(edge->view % :from) hits)}})))

(defn edges-to-cmd
  "`graph edges-to NODE`: the propositions whose object is NODE, each with its
   subject and relation."
  [args opts {:keys [cwd]}]
  (let [id (node-id "edges-to" args)
        [_ edges] (walk-graph cwd)
        hits (filter #(= id (:target %)) edges)]
    (out/ok "graph edges-to"
            {:data {:node id
                    :count (count hits)
                    :edges (mapv #(edge->view % :to) hits)}})))

(defn node-cmd
  "`graph node ID`: the node as `graph data` shows it, with what leaves it and
   what reaches it (the `parent`/`sources`/`targets` a consumer asks of a
   snapshot), or `graph/missing` (1) when the declarations name no such node."
  [args opts {:keys [cwd]}]
  (let [id (node-id "node" args)
        [nodes edges] (walk-graph cwd)
        n (first (filter #(= id (:id %)) nodes))]
    (if-not n
      (out/failure :graph/missing (str "no node " (pr-str id) " in the graph") {:node id} 1)
      (out/ok "graph node"
              {:data {:node n
                      :out (mapv #(edge->view % :from) (filter #(= id (:source %)) edges))
                      :in (mapv #(edge->view % :to) (filter #(= id (:target %)) edges))}}))))

(defn neighbors-cmd
  "`graph neighbors NODE [--relation R]`: the nodes NODE is joined to by any
   relation (or by that one), each with the relation that joins it."
  [args opts {:keys [cwd]}]
  (let [id (node-id "neighbors" args)
        rel (:relation (opts-> opts))
        [_ edges] (walk-graph cwd)
        touching (filter #(or (= id (:source %)) (= id (:target %))) edges)
        picked (if rel (filter #(= rel (:relation %)) touching) touching)]
    (out/ok "graph neighbors"
            {:data {:node id
                    :relation rel
                    :count (count picked)
                    :neighbors (mapv (fn [e]
                                       {:node (if (= id (:source e)) (:target e) (:source e))
                                        :relation (:relation e)
                                        :direction (if (= id (:source e)) "out" "in")})
                                     picked)}})))

(defn descendants-cmd
  "`graph descendants NODE --relation R`: the transitive closure of NODE over
   relation R, nearest first, as `descendants`/`children` a consumer asks of a
   snapshot; a cycle is walked once and never loops."
  [args opts {:keys [cwd]}]
  (let [id (node-id "descendants" args)
        rel (:relation (opts-> opts))]
    (when-not rel
      (cli-args/usage! "graph" "descendants"
                       "`graph descendants` needs --relation R: the relation to walk"
                       {:args (vec args)}))
    (let [[_ edges] (walk-graph cwd)
          next-of (reduce (fn [acc e]
                            (if (= rel (:relation e))
                              (update acc (:source e) (fnil conj []) (:target e))
                              acc))
                          {} edges)]
      (loop [seen [id] seen-set #{id} level [id]]
        (let [found (vec (distinct (remove seen-set (mapcat #(get next-of % []) level))))]
          (if (empty? found)
            (out/ok "graph descendants"
                    {:data {:node id :relation rel :count (dec (count seen))
                            :descendants (vec (rest seen))}})
            (recur (into seen found) (into seen-set found) found)))))))

(defn- label-of
  "The text a node shows: its `:label`, else its `:semantics` `term` or `label`, else its `:id`."
  [n]
  (or (:label n) (get-in n [:semantics :term]) (get-in n [:semantics :label]) (:id n)))

(defn- rank
  "How well a node matches `query` (lower is better): 0 the label is the query, 1 it starts
   with it, 2 the id is the query, 3 the label holds it, 4 the id holds it, nil no match."
  [n query]
  (let [q (str/lower-case query)
        label (str/lower-case (str (label-of n)))
        id (str/lower-case (str (:id n)))]
    (cond
      (= label q) 0
      (str/starts-with? label q) 1
      (= id q) 2
      (str/includes? label q) 3
      (str/includes? id q) 4
      :else nil)))

(defn parent-cmd
  "`graph parent NODE --relation R`: the nodes that reach NODE in one step over R
   (`descendants` walked backwards), nearest first; a node nobody reaches over R has none."
  [args opts {:keys [cwd]}]
  (let [id (node-id "parent" args)
        rel (:relation (opts-> opts))]
    (when-not rel
      (cli-args/usage! "graph" "parent"
                       "`graph parent` needs --relation R: the relation to walk"
                       {:args (vec args)}))
    (let [[_ edges] (walk-graph cwd)
          parents (->> edges
                       (filter #(and (= rel (:relation %)) (= id (:target %))))
                       (map #(edge->view % :to))
                       (sort-by (comp str :node))
                       vec)]
      (out/ok "graph parent"
              {:data {:node id :relation rel :count (count parents) :parents parents}}))))

(defn roots-cmd
  "`graph roots --relation R`: the tops of relation R, the nodes that reach another node
   over R and that no other node reaches over R (so a node outside R is not a root of it,
   and a cycle with no entrance has no root). Ordered by node."
  [args opts {:keys [cwd]}]
  (let [_ (no-args! "roots" args)
        rel (:relation (opts-> opts))]
    (when-not rel
      (cli-args/usage! "graph" "roots"
                       "`graph roots` needs --relation R: the relation whose tops are asked for"
                       {:args []}))
    (let [[_ edges] (walk-graph cwd)
          of-r (filter #(= rel (:relation %)) edges)
          reaching (set (map :source of-r))
          reached (set (map :target of-r))
          roots (->> (remove reached reaching) sort vec)]
      (out/ok "graph roots"
              {:data {:relation rel :count (count roots) :roots roots}}))))

(defn export-cmd
  "`graph export [-o FILE] [--relation R]`: the whole graph as the portable node-link map
   (`{\"directed\" \"multigraph\" \"graph\" \"nodes\" \"links\"}`), the shape a graph UI
   consumes; `-o FILE` writes it under the project root instead of answering with it."
  [args opts {:keys [cwd]}]
  (no-args! "export" args)
  (let [o (dissoc (opts-> opts) :kind :limit)
        [nl] (ops-stores/eval-ro cwd (if (seq o) (list 'graph-node-link o) '(graph-node-link)))
        out-file (or (:output opts) (:out opts))
        _ (when (and (some? out-file) (str/blank? (str out-file)))
            (cli-args/usage! "graph" "export" "`graph export -o FILE` needs a path, not an empty one" {}))]
    (if (some? out-file)
      ;; the written file stays inside the project, as every file this CLI writes: `..`, an
      ;; absolute path or `.git`/`.kimun` are `path/forbidden`, not a place to write (2026-12-14).
      (let [rel (ops-stores/write-project-file! cwd (str/trim out-file) (json/generate-string nl))]
        (out/ok "graph export"
                {:data {:path rel
                        :nodes (count (get nl "nodes"))
                        :links (count (get nl "links"))}}))
      (out/ok "graph export"
              {:data {:nodes (get nl "nodes")
                      :links (get nl "links")
                      :graph (dissoc nl "nodes" "links")}}))))

(defn find-cmd
  "`graph find TEXT [--kind K] [--limit N]`: the nodes whose ID or label holds TEXT, case
   insensitive, best match first (exact label, label prefix, exact ID, then the ones that
   hold it). It is text over the graph, not over the files: what the declarations name."
  [args opts {:keys [cwd]}]
  (let [query (single-arg! "find" args "text to look for")
        kind (:kind (opts-> opts))
        limit (or (:limit (opts-> opts)) 20)
        [nodes _] (walk-graph cwd)
        found (->> nodes
                   (keep (fn [n] (when-let [r (rank n query)] (assoc n ::rank r))))
                   (filter #(or (nil? kind) (= kind (name (or (:kind %) "")))))
                   (sort-by (juxt ::rank (comp str :id)))
                   (take limit)
                   (mapv #(dissoc % ::rank)))]
    (out/ok "graph find"
            {:data {:query query
                    :kind kind
                    :count (count found)
                    :nodes found}})))

(defn path-cmd
  "`graph path FROM TO [--relation R] [--directed]`: shortest path between two
   node ids as `{:from :to :path [ids] :length n}`; `:path` nil when there is none."
  [args opts {:keys [cwd]}]
  (when-not (= 2 (count args))
    (cli-args/usage! "graph" "path" "`graph path` takes FROM and TO, exactly two node ids"
                     {:args (vec args)}))
  (let [[from to] (mapv #(str/trim (str %)) args)
        _ (when (or (str/blank? from) (str/blank? to))
            (cli-args/usage! "graph" "path" "`graph path` needs two non-blank node ids" {:args (vec args)}))
        o (cond-> (dissoc (opts-> opts) :kind :limit)
            (:directed opts) (assoc :directed true))
        form (if (seq o) (list 'graph-path from to o) (list 'graph-path from to))
        [path] (ops-stores/eval-ro cwd form)]
    (out/ok "graph path"
            {:data {:from from :to to :path path
                    :length (when path (dec (count path)))}})))

(defn order-cmd
  "`graph order [--relation R]`: dependency layers of the graph
   (`{:layers [[id ...] ...] :order [id ...]}`); a cycle is `graph/cycle` (3)."
  [args opts {:keys [cwd]}]
  (no-args! "order" args)
  (let [o (dissoc (opts-> opts) :kind :limit)
        form (if (seq o) (list 'graph-order o) '(graph-order))
        [layers] (ops-stores/eval-ro cwd form)]
    (out/ok "graph order"
            {:data {:layers layers :order (vec (mapcat identity layers))}})))

(defn components-cmd
  "`graph components [--relation R]`: weakly connected components and isolated
   nodes as `{:components [[id ...] ...] :isolated [id ...]}`."
  [args opts {:keys [cwd]}]
  (no-args! "components" args)
  (let [o (dissoc (opts-> opts) :kind :limit)
        form (if (seq o) (list 'graph-components o) '(graph-components))
        [res] (ops-stores/eval-ro cwd form)]
    (out/ok "graph components" {:data res})))

(defn similar-cmd
  "`graph similar ID [--relation R] [--limit N]`: nodes that share targets with
   ID along the walked relations, as `{:node id :similar [{:id :shared}]}`."
  [args opts {:keys [cwd]}]
  (let [id (single-arg! "similar" args "node ID")
        o (dissoc (opts-> opts) :kind)
        form (if (seq o) (list 'graph-similar id o) (list 'graph-similar id))
        [pairs] (ops-stores/eval-ro cwd form)]
    (out/ok "graph similar"
            {:data {:node id
                    :similar (mapv (fn [[i n]] {:id i :shared n}) pairs)}})))

(def spec
  "Option of the `graph` command group that no other group owns; `--kind` and
   `--limit` are the shared options of `kimun.face.cli.specs`."
  {:relation {:ref "R" :desc "Only this relation, as its context writes it (graph data, graph cycles)"}
   :directed  {:desc "Follow the graph directed (graph path)" :coerce :boolean}})

(def commands
  "Subcommand name -> command fn `(fn [args opts ctx] envelope)`."
  {"data" data-cmd
   "cycles" cycles-cmd
   "edges-from" edges-from-cmd
   "edges-to" edges-to-cmd
   "node" node-cmd
   "neighbors" neighbors-cmd
   "descendants" descendants-cmd
   "find" find-cmd
   "export" export-cmd
   "parent" parent-cmd
   "roots" roots-cmd
   "path" path-cmd
   "order" order-cmd
   "components" components-cmd
   "similar" similar-cmd})

(defn dispatch
  "Runs subcommand `sub` of the `graph` group; missing or unknown is `cli/usage`."
  [sub args opts ctx]
  (if-let [f (get commands sub)]
    (f (vec args) opts ctx)
    (out/failure :cli/usage
                 (str (if sub (str "unknown subcommand `graph " sub "`") "missing subcommand for `graph`")
                      "; expected one of: " (str/join ", " (sort (keys commands))))
                 {:group "graph" :subcommand sub :known (vec (sort (keys commands)))}
                 6)))
