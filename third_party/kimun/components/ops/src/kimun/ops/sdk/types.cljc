(ns kimun.ops.sdk.types
  "Typing and structure operations of the Kernel SDK: type checks and reports, compact ASTs, structure inference and clustering."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kimun.graph.interface.db :as db]
            [kimun.graph.interface.hierarchy :as hierarchy]
            [kimun.base.interface.err :as err]
            [kimun.ports.interface.default :as host]
            [kimun.analysis.interface.ast-compact :as ast-compact]
            [kimun.declare.interface.authoring :as authoring]
            [kimun.declare.interface.propositions :as props]
            [kimun.rdf.interface.process :as rdf-process]
            [kimun.rdf.interface.shapes :as rdf-shapes]
            [kimun.typing.interface.typing :as typing]
            [kimun.ops.grammar :as grammar]))

(defn- term-of [n] (when (and (map? n) (contains? n :term)) (str (:term n))))

(defn- local [r] (last (str/split (str r) #"/")))

(defn- type-rel? [r]
  (or (contains? #{"vocab.rdf/type" "rdf/type"} (str r)) (= "isa" (local r))))

(defn operational-value-in
  "G's operational value of proposition `prop` (decision D-G, owner 2026-12-15:
   a derived index per (fact, context), never asserted, expressed with SHACL):
   `{:value :true|:false|:unknown :results [...] :shapes [...] :context c}`.

   A shape covers the fact `(R A B)` when it is declared in context `c` (default
   the fact's own), targets A (`sh:targetNode A`, or `sh:targetClass` of a type
   of A or of one of its ancestors) and has an `sh:property` whose `sh:path` is
   R. `report` is a `validate-shapes` answer: any `sh:Violation` with focus A
   and path R makes it `:false`; Warning/Info results are returned but do not;
   covered without violations is `:true`; no covering shape is `:unknown`
   (RDF's open world). Pure: reads `db`, writes nothing."
  [db prop report & {:keys [context]}]
  (let [props (:propositions db)
        A (term-of (:a prop))
        R (str (:r prop))
        ctx (str (or context (:context prop)))
        hidx (hierarchy/db-index db)
        a-types (into #{} (comp (filter #(and (type-rel? (:r %)) (= A (term-of (:a %)))))
                                (keep #(term-of (:b %))))
                      props)
        a-classes (into a-types (mapcat #(hierarchy/ancestors hidx %)) a-types)
        in-ctx (filterv #(= ctx (str (:context %))) props)
        objs (fn [r s] (into #{} (comp (filter #(and (= r (str (:r %))) (= s (term-of (:a %)))))
                                       (keep #(term-of (:b %))))
                             in-ctx))
        shapes (into #{} (comp (filter #(and (= "vocab.sh/NodeShape" (term-of (:b %))) (type-rel? (:r %))))
                               (keep #(term-of (:a %))))
                     in-ctx)
        covering (vec (sort (for [S shapes
                                  :when (or (contains? (objs "vocab.sh/targetNode" S) A)
                                            (some a-classes (objs "vocab.sh/targetClass" S)))
                                  :when (some #(contains? (objs "vocab.sh/path" %) R)
                                              (objs "vocab.sh/property" S))]
                              S)))
        results (filterv #(and (= A (str (:focus %))) (= R (str (:path %)))
                               (or (empty? covering) (contains? (set covering) (str (:source-shape %)))))
                         (:results report))
        violated? (some #(= "sh:Violation" (str (:severity %))) results)]
    {:value (cond (empty? covering) :unknown
                  violated? :false
                  :else :true)
     :results results
     :shapes covering
     :context ctx}))

(defn fns
  "The `types` entries of the SDK map (`kimun.ops.sdk/make-sdk-fns`). `ctx` holds the
   project `:root`, `:current-db` (live db thunk), `:read-now`, `:ensure-writable!`,
   `:session-box` and `:repo-files` (project file list thunk)."
  [{:keys [root current-db read-now ensure-writable! session-box repo-files]}]
  (let [_ nil]
    {'operational-value
     (let [ov (fn [prop-id opts]
                (let [db (current-db)
                      raw (str prop-id)
                      id (if (str/starts-with? raw "prop:") (subs raw 5) raw)
                      p (first (filter #(= id (:id %)) (:propositions db)))]
                  (when-not p
                    (err/raise :query/unknown-proposition (str "no proposition with id " id) {:id id}))
                  (when-not (fs/exists? (rdf-process/python-path))
                    (err/raise :semantic/unavailable "the operational value needs the SHACL engine; create it with `bb semantic-env`" {}))
                  (operational-value-in db p
                                        (rdf-shapes/validate-shapes host/host db (rdf-process/engine)
                                                                    {:read-now read-now :grammar-db (grammar/grammar-db)})
                                        :context (:context opts))))]
       (fn
         ([prop-id] (ov prop-id {}))
         ([prop-id opts] (ov prop-id (or opts {})))))

     'check-types
     (fn []
       (let [db (current-db)
             base (typing/validate host/host db {:read-now read-now})]
         (if (fs/exists? (rdf-process/python-path))
           (assoc base :shacl (rdf-shapes/validate-shapes host/host db (rdf-process/engine) {:read-now read-now :grammar-db (grammar/grammar-db)}))
           base)))

     'type-report
     (fn []
       (let [db (current-db)
             base (typing/validate host/host db {:read-now read-now})
             val-res (if (fs/exists? (rdf-process/python-path))
                       (assoc base :shacl (rdf-shapes/validate-shapes host/host db (rdf-process/engine) {:read-now read-now :grammar-db (grammar/grammar-db)}))
                       base)]
         {:types (db/types db)
          :bindings (db/typed-nodes db)
          :validation val-res}))

     'compact-ast
     (fn
       ([rel-path]
        (let [{:keys [abs rel]} (authoring/safe-project-path root rel-path {:must-exist? true})]
          (ast-compact/compact-ast host/host rel (slurp (str abs)))))
       ([rel-path opts]
        (let [{:keys [abs rel]} (authoring/safe-project-path root rel-path {:must-exist? true})
              text (or (:text opts) (slurp (str abs)))]
          (ast-compact/compact-ast host/host rel text opts))))

     'infer-structure
     (fn [rel-path]
       (let [{:keys [abs rel]} (authoring/safe-project-path root rel-path {:must-exist? true})]
         (ast-compact/infer-structure host/host rel (slurp (str abs)))))

     'cluster-structures
     (fn [pattern]
       (let [paths (props/members (str pattern) (repo-files))
             items (keep (fn [rel]
                           (when-let [t (read-now rel)]
                             {:path rel :text t}))
                         paths)]
         (ast-compact/cluster-structures host/host items)))}))
