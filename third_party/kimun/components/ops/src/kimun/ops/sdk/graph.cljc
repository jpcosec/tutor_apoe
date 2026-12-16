(ns kimun.ops.sdk.graph
  "Graph and view operations of the Kernel SDK: graph data, node-link export,
   cycles, neighborhoods, centrality, paths, order, components, similarity, notations,
   rendering and spec export."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kimun.analysis.interface.analysis :as analysis]
            [kimun.analysis.interface.io :as analysis-io]
            [kimun.notation.interface.notation :as notation]
            [kimun.notation.interface.spec-export :as spec-export]
            [kimun.notation.interface.spec-read :as spec-read]
            [kimun.typing.interface.members :as members-of]
            [kimun.views.interface.graph :as graph-db]
            [kimun.views.interface.traversal :as traversal]
            [kimun.views.interface.views :as views]))

(defn- node-label
  "Compact human-readable label for a `kimun.lib.views.model` node entry."
  [id {:keys [type semantics]}]
  (case type
    "term" (or (:term semantics) id)
    "anchor" (let [p (:path semantics)
                   loc (:locator semantics)]
               (if (seq loc) (str p " " (pr-str loc)) p))
    "files" (or (:pattern semantics) id)
    "generated" (or (:path semantics) id)
    "proposition" (subs (or (:id semantics) id) 0 (min 10 (count (or (:id semantics) id))))
    (str (or (:value semantics) id))))

(defn graph-from-db
  "Projects `kimun.kernel.graph.db` into `{:nodes :edges :stats}` via `graph-db/db->graph`,
   applying optional filters `{:relation str :kind str :limit n}`."
  ([db] (graph-from-db db {}))
  ([db {:keys [relation kind limit] :or {limit 300}}]
   (let [g (graph-db/db->graph db)
         all-nodes (:nodes g)
         all-edges (:edges g)
         rel-names (vec (sort (distinct (map :type all-edges))))
         kind-counts (frequencies (map (comp :type val) all-nodes))
         filtered-edges (cond->> all-edges
                          (and (string? relation) (not (str/blank? relation)))
                          (filter #(= relation (:type %)))

                          (and (string? kind) (not (str/blank? kind)))
                          (filter #(or (= kind (get-in all-nodes [(:from %) :type]))
                                       (= kind (get-in all-nodes [(:to %) :type])))))
         capped-edges (vec (take (max 1 (long (or limit 300))) filtered-edges))
         edge-node-ids (into #{} (mapcat (juxt :from :to)) capped-edges)
         ;; A filter's answer is empty when nothing matches it: `--relation` that no edge has used
         ;; to answer every node with no edges (`graph-node-link` fixed the same thing, 2026-12-14).
         rel? (and (string? relation) (not (str/blank? relation)))
         kind? (and (string? kind) (not (str/blank? kind)))
         filtered-nodes (cond
                          (seq capped-edges)
                          (select-keys all-nodes edge-node-ids)

                          kind?
                          (into {} (filter #(= kind (:type (val %)))) all-nodes)

                          rel?
                          {}

                          :else
                          (into {} (take (max 1 (long (or limit 300)))) all-nodes))
         node-list (->> filtered-nodes
                        (map (fn [[id {:keys [type semantics facets]}]]
                               {:id id
                                :label (node-label id {:type type :semantics semantics})
                                :kind type
                                :semantics semantics
                                :types (vec (or (:types facets) []))}))
                        (sort-by :id)
                        vec)
         edge-list (mapv (fn [e]
                           {:id (or (get-in e [:metadata :id])
                                    (str (:from e) "->" (:type e) "->" (:to e)))
                            :source (:from e)
                            :target (:to e)
                            :relation (:type e)
                            :context (get-in e [:metadata :context])
                            :at (get-in e [:metadata :at])})
                         capped-edges)]
     {:nodes node-list
      :edges edge-list
      :stats {:nodes (count all-nodes)
              :edges (count all-edges)
              :returned-nodes (count node-list)
              :returned-edges (count edge-list)
              :relations rel-names
              :kinds (into {} (map (fn [[k v]] [(str k) v])) kind-counts)}})))

(defn- project-notations
  "`{id notation}` of `<root>/kimun/notations/*.edn` (the id is the file
   name), read with `notation/read-notation`."
  [root]
  (let [dir (fs/path root "kimun" "notations")]
    (if (fs/directory? dir)
      (into {} (for [f (sort (map str (fs/glob dir "*.edn")))
                     :let [id (str/replace (str (fs/file-name f)) #"\.edn$" "")]]
                 [id (notation/read-notation id (slurp f) (str "kimun/notations/" id ".edn"))]))
      {})))

(defn- walked-relations
  "The relations an analysis walks from SDK `opts`: `:relations` (a
   collection, or \"*\" for all), else `[:relation]`, else nil (the authored ones)."
  [opts]
  (let [{:keys [relations relation]} opts]
    (cond
      (= "*" relations) "*"
      (some? relations) (mapv str relations)
      (some? relation) [(str relation)]
      :else nil)))

(defn- graph-components
  "`{:components :isolated}` of graph `g` under SDK `opts`."
  [g opts]
  (let [rels (walked-relations opts)
        tys (some->> (:node-types opts) (mapv str))]
    {:components (analysis/components g :relations rels :node-types tys)
     :isolated (analysis/isolated g :relations rels :node-types tys)}))

(defn fns
  "The `graph` entries of the SDK map (`kimun.ops.sdk/make-sdk-fns`). `ctx` holds the
   project `:root`, `:current-db` (live db thunk), `:read-now`, `:ensure-writable!`,
   `:session-box` and `:repo-files` (project file list thunk)."
  [{:keys [root current-db read-now ensure-writable! session-box repo-files]}]
  (let [exportable (fn [x nid]
                     ;; [drawn-view export-opts] of view x drawn with notation nid
                     (let [x (if (symbol? x) (str x) x)
                           db (current-db)
                           n (notation/notation (project-notations root) (str nid))
                           _ (spec-export/spec-type (:id n))
                           vd (views/view-data db x {:default-edges "all"})
                           declared (when (:view vd) (get-in db [:views (:view vd)]))]
                       [(notation/resolve-view vd n)
                        {:view (:view vd) :doc (:doc declared) :focus (:focus (:spec vd))}]))
        ]
    {'graph-data
     (fn
       ([] (graph-from-db (current-db) {}))
       ([opts] (graph-from-db (current-db) (or opts {}))))

     'graph-node-link
    (fn
      ([]
       (analysis-io/to-node-link (graph-db/db->graph (current-db))))
      ([opts]
       ;; With `:relation` the answer is that relation's links **and the nodes they touch**: keeping
       ;; every node of the graph left orphans behind (a filter by an unknown relation answered with
       ;; nodes and no links, 2026-12-14).
       (analysis-io/to-node-link
        (let [g (graph-db/db->graph (current-db))
              rels (when (:relation opts) #{(:relation opts)})]
          (if (seq rels)
            (let [edges (filterv #(contains? rels (:type %)) (:edges g))
                  touched (into #{} (mapcat (juxt :from :to)) edges)]
              (-> g
                  (assoc :edges edges)
                  (update :nodes #(into {} (filter (fn [[id _]] (contains? touched id))) %))))
            g)))))

    'graph-cycles
     (fn
       ([] (analysis/cycles (graph-db/db->graph (current-db))))
       ([opts] (let [{:keys [relation limit]} opts
                     rels (when relation [relation])]
                 (analysis/cycles (graph-db/db->graph (current-db))
                                  :relations rels
                                  :limit (or limit 20)))))

     'graph-neighborhood
     (fn
       ([id] (vec (sort (traversal/neighborhood-by-direction (graph-db/db->graph (current-db)) [(str id)] 1 "both"))))
       ([id opts]
        (let [{:keys [depth direction relations]} opts]
          (vec (sort (traversal/neighborhood-by-direction
                      (graph-db/db->graph (current-db))
                      [(str id)]
                      (or depth 1)
                      (or direction "both")
                      :types (when relations (set relations))))))))

     'graph-central
     (fn
       ([] (analysis/central (graph-db/db->graph (current-db))))
       ([opts]
        (let [{:keys [metric limit relation]} opts]
          (analysis/central (graph-db/db->graph (current-db))
                            :kind (or metric "pagerank")
                            :relations (when relation [relation])
                            :limit (or limit 20)))))

;; ---- graph analysis and text links (como-funciona.md §4 point 12)
     'members-under
     (fn [concept] (members-of/members-under (current-db) (str concept)))

     'graph-path
     (fn
       ([from to] (analysis/path-between (graph-db/db->graph (current-db)) (str from) (str to)))
       ([from to opts]
        (analysis/path-between (graph-db/db->graph (current-db)) (str from) (str to)
                               :relations (walked-relations opts)
                               :directed (boolean (:directed opts)))))

     'graph-order
     (fn
       ([] (analysis/layers (graph-db/db->graph (current-db))))
       ([opts] (analysis/layers (graph-db/db->graph (current-db)) :relations (walked-relations opts))))

     'graph-components
     (fn
       ([] (graph-components (graph-db/db->graph (current-db)) {}))
       ([opts] (graph-components (graph-db/db->graph (current-db)) (or opts {}))))

     'graph-similar
     (fn
       ([id] (analysis/similar-to (graph-db/db->graph (current-db)) (str id) :relations nil))
       ([id opts]
        (analysis/similar-to (graph-db/db->graph (current-db)) (str id)
                             :relations (walked-relations opts)
                             :limit (or (:limit opts) 10)
                             :node-types (some->> (:node-types opts) (mapv str)))))

     'notations
     (fn [] (notation/catalog (project-notations root)))

     'render-view
     (fn
       ([x] (let [vd (views/view-data (current-db) (if (symbol? x) (str x) x) {:default-edges "all"})]
              (notation/resolve-view vd (notation/notation (project-notations root)
                                                           (notation/default-id (:spec vd))))))
       ([x nid] (let [vd (views/view-data (current-db) (if (symbol? x) (str x) x) {:default-edges "all"})]
                  (notation/resolve-view vd (notation/notation (project-notations root) (str nid))))))

     'export-spec
     (fn [x nid]
       (let [[r opts] (exportable x nid)]
         (spec-export/view->yaml r opts)))

     'export-check
     (fn [x nid]
       (let [[r opts] (exportable x nid)]
         (spec-export/export-check r opts spec-read/read-spec)))}))
