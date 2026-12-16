(ns kimun.ops.sdk.rdf
  "RDF operations of the Kernel SDK: SHACL shapes, RDF export and its check, semantic health, SPARQL, reasoning and vocabulary overlaps."
  (:require [kimun.anchoring.interface.declared :as declared-anchors]
            [kimun.base.interface.err :as err]
            [kimun.ports.interface.default :as host]
            [kimun.languages.interface.languages :as languages]
            [kimun.rdf.interface.engine :as rdf-engine]
            [kimun.rdf.interface.overlaps :as rdf-overlaps]
            [kimun.rdf.interface.process :as rdf-process]
            [kimun.rdf.interface.reason :as rdf-reason]
            [kimun.rdf.interface.shapes :as rdf-shapes]
            [kimun.rdf.interface.sparql :as rdf-sparql]
            [kimun.rdf.interface.turtle :as rdf]
            [kimun.session.interface.session :as session]
            [kimun.ops.grammar :as grammar]))

(defn- anchor-resolution
  "The resolution of the anchors of `db` as the RDF export takes it (option
   `:anchors`, `kimun.lib.rdf.turtle/resolved-anchors`): their states now
   (`kimun.kernel.anchoring.declared/states` with `languages/default` over
   `read-now`) and the text of their files. A declaration whose locator does
   not read leaves every anchor without selectors (the export lists them in
   `:lost`) instead of failing the export."
  [db read-now]
  (let [ps (filterv (fn [p] (some #(and (map? %) (:anchor %)) [(:a p) (:b p)])) (:propositions db))
        rows (err/rescue-any (fn [_] [])
                             (declared-anchors/states host/host ps {:read-now read-now :languages languages/default}))
        texts (into {} (for [path (distinct (keep (comp :path :anchor) rows))
                             :let [t (read-now path)]
                             :when t]
                         [path t]))]
    (rdf/resolved-anchors rows texts)))

(defn- rdf-opts
  "The options of `kimun.lib.rdf.turtle/compile-db` from SDK `opts`: `:format`
   as a keyword (a string from JSON clients too), `:contexts` as a set, and
   `:anchors` the resolution of the anchors of `db` over `read-now`
   (`anchor-resolution`), so each one carries its Web Annotation selectors."
  [db read-now opts]
  (cond-> {:anchors (anchor-resolution db read-now)}
    (:format opts) (assoc :format (keyword (name (:format opts))))
    (some? (:contexts opts)) (assoc :contexts (set (map str (:contexts opts))))))

(defn- rdf-check
  "Compiles `db` with `opts` to Turtle/TriG and to N-Quads and compares both in
   the semantic engine: `{:isomorphic :triples :only-turtle :only-reference :lost}`."
  [db opts]
  (let [out (rdf/compile-db db opts)
        ref-out (rdf/compile-nquads db opts)
        r (rdf-engine/isomorphic (rdf-process/engine)
                                 {:text (:text out) :format (:format out)}
                                 {:text (:text ref-out) :format :nquads})]
    {:isomorphic (:isomorphic r)
     :triples (:triples out)
     :only-turtle (:only-a r)
     :only-reference (:only-b r)
     :lost (:lost out)}))

(defn fns
  "The `rdf` entries of the SDK map (`kimun.ops.sdk/make-sdk-fns`). `ctx` holds the
   project `:root`, `:current-db` (live db thunk), `:read-now`, `:ensure-writable!`,
   `:session-box` and `:repo-files` (project file list thunk)."
  [{:keys [root current-db read-now ensure-writable! session-box repo-files]}]
  (let [_ nil]
    {'validate-shapes
     (fn
       ([] (rdf-shapes/validate-shapes host/host (current-db) (rdf-process/engine) {:read-now read-now :grammar-db (grammar/grammar-db)}))
       ([shape-name]
        (rdf-shapes/validate-shapes host/host (current-db) (rdf-process/engine)
                                    {:read-now read-now :shape (when shape-name (str shape-name)) :grammar-db (grammar/grammar-db)})))

     'export-rdf
     (fn
       ([] (let [d (current-db)] (select-keys (rdf/compile-db d (rdf-opts d read-now {})) [:format :text :triples :lost])))
       ([opts] (let [d (current-db)] (select-keys (rdf/compile-db d (rdf-opts d read-now opts)) [:format :text :triples :lost]))))

     'export-rdf-check
     (fn
       ([] (let [d (current-db)] (rdf-check d (rdf-opts d read-now {}))))
       ([opts] (let [d (current-db)] (rdf-check d (rdf-opts d read-now opts)))))

     'semantic-health
     (fn [] (rdf-engine/health (rdf-process/engine)))

     'sparql
     (fn
       ([q] (rdf-sparql/query (current-db) q {}))
       ([q opts] (rdf-sparql/query (current-db) q (or opts {}))))

     'reason
     (fn
       ([] (let [_ (ensure-writable! "reason")
                 {:keys [ops result]} (rdf-reason/reason-ops host/host (current-db) (rdf-process/engine) {:grammar-db (grammar/grammar-db)})]
             (when (seq ops) (session/transact! @session-box ops))
             result))
       ([opts] (let [_ (ensure-writable! "reason")
                     {:keys [ops result]} (rdf-reason/reason-ops host/host (current-db) (rdf-process/engine) (assoc (or opts {}) :grammar-db (grammar/grammar-db)))]
                 (when (seq ops) (session/transact! @session-box ops))
                 result)))

     'vocab-overlaps
     (fn
       ([] (rdf-overlaps/compute-overlaps {}))
       ([opts] (rdf-overlaps/compute-overlaps (or opts {}))))}))
