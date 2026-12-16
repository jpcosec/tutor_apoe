(ns kimun.session.engine-mappings
  "Standard Ring 2 projections from canonical `kimun.kernel.graph.db` onto
   relational (Postgres / W3C Direct Mapping + R2RML) and property-graph
   (Neo4j / W3C RDF-star -> LPG / neosemantics) storage layouts."
  (:require [clojure.string :as str]
            [kimun.base.interface.ref :as ref]
            [kimun.graph.interface.db :as db]
            [kimun.graph.interface.types :as types]))

(defn- node-record
  "Projects one canonical proposition endpoint `node` into a normalized
   entity descriptor `{:id :kind :label :spec}` suitable for SQL or LPG nodes."
  [node]
  (let [nid (ref/node-id node)
        kind (types/node-kind node)
        lbl (cond
              (and (map? node) (contains? node :term)) (:term node)
              (and (map? node) (contains? node :anchor))
              (let [{:keys [path locator]} (:anchor node)]
                (if (seq locator) (str path "#" (pr-str locator)) path))
              (and (map? node) (contains? node :files)) (:files node)
              (and (map? node) (contains? node :generated)) (get-in node [:generated :path])
              (and (map? node) (contains? node :proposition)) (:proposition node)
              (and (map? node) (contains? node :literal)) (str (:literal node))
              :else (str node))]
    {:id nid
     :kind (name kind)
     :label lbl
     :meta-edn (pr-str node)}))

(defn db->pg-rows
  "Projects canonical `db` onto relational Postgres/SQL tables following W3C
   Direct Mapping / R2RML conventions:
   - `:entities` (`id` PK, `kind`, `label`, `meta_edn`)
   - `:propositions` (`id` PK, `r`, `a_id` FK, `b_id` FK, `context`, `how`,
     `by`, `replaces`, `reason`, `why`, `source_file`, `at_file`, `at_line`, `meta_edn`)
   - `:activities` (optional PROV activity log rows passed in `:activities`)
   - `:watermarks` (optional watermark row passed in `:watermark`)."
  ([db] (db->pg-rows db {}))
  ([db {:keys [activities watermark]}]
   (let [props (vec (or (:propositions db) []))
         raw-nodes (mapcat (fn [p] [(:a p) (:b p)]) props)
         entities (->> raw-nodes
                       (map node-record)
                       (reduce (fn [m row] (if (contains? m (:id row)) m (assoc m (:id row) row))) {})
                       vals
                       (sort-by :id)
                       vec)
         prop-rows (mapv (fn [p]
                           {:id (:id p)
                            :r (:r p)
                            :a_id (ref/node-id (:a p))
                            :b_id (ref/node-id (:b p))
                            :context (:context p)
                            :how (some-> (:how p) name)
                            :by (:by p)
                            :replaces (:replaces p)
                            :reason (:reason p)
                            :why (:why p)
                            :source_file (db/prop-source-file p)
                            :at_file (get-in p [:at :file])
                            :at_line (get-in p [:at :line])
                            :meta_edn (pr-str p)})
                         props)
         act-rows (mapv (fn [a]
                          {:id (:id a)
                           :actor (:actor a)
                           :at (:at a)
                           :retracted_count (count (:retract-sources a))
                           :asserted_count (count (:generated a))
                           :meta_edn (pr-str a)})
                        (or activities []))
         wm-rows (if watermark
                   [{:id "kimun:watermark"
                     :schema_version (:schema-version watermark)
                     :head (:head watermark)
                     :decl_fp (:decl-fp watermark)
                     :meta_edn (pr-str watermark)}]
                   [])]
     {:entities entities
      :propositions prop-rows
      :activities act-rows
      :watermarks wm-rows})))

(defn- sanitize-rel-label
  "Sanitizes relation name `r` into an upper-snake Neo4j relationship type."
  [r]
  (-> (str r)
      (str/replace #"[^A-Za-z0-9]+" "_")
      (str/replace #"^_+|_+$" "")
      str/upper-case
      (as-> s (if (str/blank? s) "REL" s))))

(defn db->lpg-graph
  "Projects canonical `db` onto a Neo4j / Labeled Property Graph structure
   following W3C RDF-star -> LPG conventions (`neosemantics` style) so both
   direct entity traversal and reified metapropositions (`prop:<id>`) + PROV
   activities (`:Activity`) are first-class:
   - `:Entity` nodes (`id`, `kind`, `label`)
   - `:Proposition` nodes (`id`, `r`, `how`, `by`, `context`, `source_file`, `replaces`)
     linked via `:SUBJECT` and `:OBJECT` (preserving nested `prop:<id>` edges)
   - optional direct `:REL` summary edges when `:include-direct-edges?` is true
   - `:Activity` nodes linked via `:WAS_ASSOCIATED_WITH` / `:GENERATED`."
  ([db] (db->lpg-graph db {}))
  ([db {:keys [activities include-direct-edges?] :or {include-direct-edges? true}}]
   (let [pg (db->pg-rows db {:activities activities})
         entity-nodes (mapv (fn [e]
                              {:id (:id e)
                               :labels ["Entity" (str/capitalize (:kind e))]
                               :props {:id (:id e) :kind (:kind e) :label (:label e)}})
                            (:entities pg))
         prop-nodes (mapv (fn [p]
                            (let [pid (str "prop:" (:id p))]
                              {:id pid
                               :labels ["Proposition"]
                               :props (into {}
                                            (remove (comp nil? val))
                                            {:id (:id p)
                                             :r (:r p)
                                             :how (:how p)
                                             :by (:by p)
                                             :context (:context p)
                                             :replaces (:replaces p)
                                             :source_file (:source_file p)})}))
                          (:propositions pg))
         struct-rels (mapcat (fn [p]
                               (let [pid (str "prop:" (:id p))]
                                 [{:type "SUBJECT" :from pid :to (:a_id p) :props {}}
                                  {:type "OBJECT" :from pid :to (:b_id p) :props {}}]))
                             (:propositions pg))
         direct-rels (when include-direct-edges?
                       (mapv (fn [p]
                               {:type (sanitize-rel-label (:r p))
                                :from (:a_id p)
                                :to (:b_id p)
                                :props (into {}
                                             (remove (comp nil? val))
                                             {:prop_id (:id p)
                                              :relation (:r p)
                                              :how (:how p)
                                              :by (:by p)})})
                             (:propositions pg)))
         act-nodes (mapcat (fn [a]
                             (let [aid (str "act:" (:id a))
                                   agent-id (when (:actor a) (str "agent:" (:actor a)))]
                               (cond-> [{:id aid
                                         :labels ["Activity"]
                                         :props {:id (:id a) :at (:at a) :actor (:actor a)}}]
                                 agent-id (conj {:id agent-id
                                                 :labels ["Agent"]
                                                 :props {:name (:actor a)}}))))
                           (or activities []))
         act-rels (mapcat (fn [a]
                            (let [aid (str "act:" (:id a))
                                  agent-id (when (:actor a) (str "agent:" (:actor a)))]
                              (cond-> (vec (for [g (:generated a)]
                                             {:type "GENERATED" :from aid :to (str g) :props {}}))
                                agent-id (conj {:type "WAS_ASSOCIATED_WITH" :from aid :to agent-id :props {}}))))
                          (or activities []))]
     {:nodes (->> (concat entity-nodes prop-nodes act-nodes)
                  (reduce (fn [m n] (if (contains? m (:id n)) m (assoc m (:id n) n))) {})
                  vals
                  (sort-by :id)
                  vec)
      :relationships (vec (concat struct-rels direct-rels act-rels))})))
