(ns kimun.views.graph
  "Ring 3 adapter projecting governed propositions and `kimun.kernel.graph.db` values
   onto `kimun.lib.views.model` so graph analyses (`cycles`, `path`, `neighborhood`,
   `components`, `central`, `isolated`, `order`, `similar`, `export`) operate
   directly on governed knowledge graphs without requiring a `.kimun` store."
  (:require [kimun.views.model :as m]
            [kimun.base.interface.ref :as ref]
            [kimun.graph.interface.db :as db]
            [kimun.graph.interface.hierarchy :as hierarchy]
            [kimun.graph.interface.types :as types]))

(defn- canonical
  "Graph `g` with every node carrying `:type`, `:semantics` and `:facets`
   (maps, possibly empty) and every edge exactly `:from :to :type :metadata`."
  [g]
  (m/graph (map (fn [[id a]] [id {:type (:type a) :semantics (or (:semantics a) {}) :facets (or (:facets a) {})}])
                (:nodes g))
           (map (fn [e] {:from (:from e) :to (:to e) :type (:type e) :metadata (or (:metadata e) {})})
                (:edges g))))

(defn- node-attrs
  "Builds canonical `{:type :semantics :facets}` attributes for proposition `node`."
  [hidx node bound-types]
  (let [k (types/node-kind node)
        base-semantics (case k
                         :term {:term (:term node) :ancestors (hierarchy/ancestors hidx (:term node))}
                         :anchor {:path (get-in node [:anchor :path]) :locator (vec (or (get-in node [:anchor :locator]) []))}
                         :files {:pattern (:files node)}
                         :generated {:path (get-in node [:generated :path])}
                         :proposition {:id (:proposition node)}
                         :literal {:value node}
                         {})]
    {:type (name k)
     :semantics base-semantics
     :facets (cond-> {}
               (seq bound-types) (assoc :types (vec (sort bound-types))))}))

(defn- reify-proposition-nodes
  "The edges of the triple each proposition node reifies. A proposition named as a term
   (`{:proposition id}`, written `prop:<id>`) is a node of the graph whose own triple was not
   otherwise visible: it gets `vocab.rdf/subject`, `vocab.rdf/predicate` and `vocab.rdf/object`
   edges to the three terms it joins (the RDF projection states the same as `rdf:Statement`)."
  [nodes edges propositions hidx by-id]
  (let [by-prop-id (into {} (keep #(when (:id %) [(:id %) %])) propositions)]
    (reduce (fn [[ns es] [nid {:keys [type semantics]}]]
              (if-let [p (and (= "proposition" type) (get by-prop-id (:id semantics)))]
                (reduce (fn [[ns es] [rel node]]
                          (let [tid (ref/node-id node)]
                            [(assoc ns tid (node-attrs hidx node (get by-id tid)))
                             (conj es {:from nid :to tid :type rel
                                       :metadata (cond-> {:id (:id p)}
                                                   (:context p) (assoc :context (:context p))
                                                   (:at p) (assoc :at (:at p)))})]))
                        [ns es]
                        [["vocab.rdf/subject" (:a p)]
                         ["vocab.rdf/predicate" {:term (:r p)}]
                         ["vocab.rdf/object" (:b p)]])
                [ns es]))
            [nodes edges]
            (seq nodes))))

(defn propositions->graph
  "Projects a sequence of evaluated/read `propositions` onto a canonical
   `kimun.lib.views.model` graph. Optional `opts` map accepts `:type-bindings`
   (as returned by `kernel.db/typed-nodes`) to attach `:facets {:types [...]}`
   and `:hierarchy` (`kimun.kernel.graph.hierarchy/index`). Each edge's
   `:metadata` carries the proposition's `:id`, `:context`, `:at`, `:how` and
   `:by` (the ones it has)."
  ([propositions] (propositions->graph propositions {}))
  ([propositions {:keys [type-bindings hierarchy]}]
   (let [hidx (or hierarchy (hierarchy/index propositions))
         by-id (reduce (fn [acc {:keys [target type]}]
                         (update acc (ref/node-id target) (fnil conj #{}) type))
                       {}
                       type-bindings)
         nodes (reduce (fn [m p]
                         (let [a (:a p)
                               b (:b p)
                               aid (ref/node-id a)
                               bid (ref/node-id b)]
                           (-> m
                               (assoc aid (node-attrs hidx a (get by-id aid)))
                               (assoc bid (node-attrs hidx b (get by-id bid))))))
                       (into {}
                             (for [{:keys [target]} type-bindings
                                   :let [nid (ref/node-id target)]]
                               [nid (node-attrs hidx target (get by-id nid))]))
                       propositions)
         edges (mapv (fn [p]
                       {:from (ref/node-id (:a p))
                        :to (ref/node-id (:b p))
                        :type (:r p)
                        :metadata (cond-> {:id (:id p)}
                                    (:context p) (assoc :context (:context p))
                                    (:at p) (assoc :at (:at p))
                                    (:how p) (assoc :how (:how p))
                                    (:by p) (assoc :by (:by p)))})
                     propositions)
         [nodes edges] (reify-proposition-nodes nodes edges propositions hidx by-id)]
     (canonical (m/graph nodes edges)))))

(defn db->graph
  "Projects a `kimun.kernel.graph.db` database value (its non-calculated
   `:propositions` and `:type-bindings`, plus its `rdfs:subClassOf` hierarchy)
   onto a canonical `kimun.lib.views.model` graph."
  [db]
  (let [visible (remove #(= hierarchy/calculated-by (:by %)) (:propositions db))]
    (propositions->graph visible
                         {:type-bindings (db/type-bindings db)
                          :hierarchy (hierarchy/db-index db)})))
