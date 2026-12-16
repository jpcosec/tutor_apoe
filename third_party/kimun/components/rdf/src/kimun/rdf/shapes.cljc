(ns kimun.rdf.shapes
  "SHACL shape validation through the semantic adapter (`pyshacl`): compiles
   `def-type` definitions and direct `(sh/NodeShape ...)` declarations to Turtle
   shapes graphs, projects resolved anchor/node text and kinds to `kimun:text`
   and `kimun:kind`, and maps `sh:ValidationResult` reports back to Kimun refs."
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.base.interface.ref :as ref]
            [kimun.graph.interface.db :as db]
            [kimun.graph.interface.types :as types]
            [kimun.rdf.engine :as engine]
            [kimun.rdf.iri :as iri]
            [kimun.rdf.process :as process]
            [kimun.rdf.turtle :as turtle]
            [kimun.typing.interface.typing :as typing]))

(def ^:private sh-ns
  "W3C SHACL namespace IRI."
  "http://www.w3.org/ns/shacl#")

(defn- kind-tags
  "All compatible `kimun:kind` strings for resolved typing target `r`."
  [{:keys [target-kind selector-key]}]
  (let [base (case target-kind
               :markdown ["markdown" "document" "file"]
               :document ["document" "file"]
               :file ["file"]
               :code ["code" "file"]
               :definition (cond-> ["definition" "code"]
                             selector-key (conj (name selector-key)))
               :ns ["ns" "code"]
               :docstring (cond-> ["docstring"]
                            selector-key (conj (name selector-key)))
               (when target-kind [(name target-kind)]))]
    (distinct (remove nil? base))))

(defn data-graph
  "Compiles the session `db` plus resolved `:text` (`kimun:text`) and compatible
   `:kind` (`kimun:kind`) triples of every typed target under `opts` (`:read-now`,
   `:grammar-db` the grammar vocabularies, required) to Turtle text."
  [host db opts]
   (let [g-db (or (:grammar-db opts) (err/raise :rdf/no-grammar "the grammar vocabularies db (`:grammar-db`, kimun.ops.grammar/grammar-db) is required" {}))
         export-db (update db :contexts #(merge (:contexts g-db) %))
         iris (iri/context-iris export-db)
         {base-qs :quads} (turtle/quads export-db {:provenance? false :relation-meta? false :shapes? false})
         resolved (typing/resolve-texts host db opts)
         p-text {:iri (iri/vocab "text")}
         p-kind {:iri (iri/vocab "kind")}
         extra-qs (mapcat (fn [entry]
                            (let [tgt (:target entry)
                                  r (get resolved tgt)
                                  s-iri (iri/node-iri iris tgt)]
                              (when (and s-iri (:ok? r))
                                (let [s {:iri s-iri}
                                      ks (map (fn [k] [s p-kind {:lex k} nil]) (kind-tags r))]
                                  (if (string? (:text r))
                                    (conj ks [s p-text {:lex (:text r)} nil])
                                    ks)))))
                          (db/typed-nodes db))
         all-qs (vec (distinct (concat base-qs extra-qs)))]
     (:text (turtle/compile-quads export-db all-qs :turtle))))

(defn- bnode-term?
  "True when `node` is a compiled blank node `^_[0-9a-f]{20}$`."
  [node]
  (and (map? node) (not (:iri node)) (string? (:term node))
       (re-matches #"^_[0-9a-f]{20}$" (:term node))))

(defn- node-shape-prop?
  "True when proposition `p` declares a `sh:NodeShape` type binding."
  [p]
  (and (contains? #{"isa" "rdf/type" "vocab.rdf/type"} (:r p))
       (= {:term "vocab.sh/NodeShape"} (:b p))))

(defn- direct-shape-quads
  "Extracts `[s p o nil]` quads for direct `(sh/NodeShape S ...)` propositions in
   `db`, filtering by `shape-name` when given, plus their reachable blank nodes."
  [iris db shape-name]
  (let [shape-roots (into #{}
                          (keep (fn [p]
                                  (when (and (node-shape-prop? p)
                                             (map? (:a p))
                                             (contains? (:a p) :term))
                                    (let [t (:term (:a p))]
                                      (when (or (nil? shape-name)
                                                (= t shape-name)
                                                (str/ends-with? t (str "/" shape-name)))
                                        (:a p))))))
                          (:propositions db))
        by-subj (group-by :a (:propositions db))]
    (when (seq shape-roots)
      (loop [frontier (vec shape-roots)
             seen #{}
             out []]
        (if (empty? frontier)
          (let [{:keys [quads]} (turtle/quads (assoc db :propositions out :types {})
                                              {:provenance? false :relation-meta? false :shapes? false})]
            quads)
          (let [cur (peek frontier)
                rest-f (pop frontier)]
            (if (contains? seen cur)
              (recur rest-f seen out)
              (let [ps (get by-subj cur)
                    next-nodes (for [p ps
                                     b (if (vector? (:b p)) (:b p) [(:b p)])
                                     :when (bnode-term? b)]
                                 b)]
                (recur (into rest-f next-nodes)
                       (conj seen cur)
                       (into out ps))))))))))

(defn shapes-graph
  "Compiles `def-type` SHACL shapes and direct `(sh/NodeShape ...)` declarations
   from `db` to Turtle, optionally restricted to `:shape` of `opts`; `:grammar-db`
   (the grammar vocabularies) is required."
  [db opts]
   (let [shape-name (:shape opts)
         g-db (or (:grammar-db opts) (err/raise :rdf/no-grammar "the grammar vocabularies db (`:grammar-db`, kimun.ops.grammar/grammar-db) is required" {}))
         export-db (update db :contexts #(merge (:contexts g-db) %))
         iris (iri/context-iris export-db)
         sname (when (and (some? shape-name) (not (str/blank? (str shape-name))))
                 (str shape-name))
         type-qs (mapcat (fn [[t v]]
                           (when (or (nil? sname)
                                     (= t sname)
                                     (= (str t ".shape") sname))
                             (turtle/type-shape-quads iris t v)))
                         (sort-by key (:types db)))
         direct-qs (direct-shape-quads iris export-db sname)
         all-qs (vec (distinct (concat type-qs direct-qs)))]
     (:text (turtle/compile-quads (assoc export-db :contexts (assoc (:contexts export-db) "vocab.sh" {:iri sh-ns}))
                                  all-qs :turtle))))

(defn- decode-n3
  "Maps an N3 term string returned by pySHACL back to a Kimun ref or value."
  [iris raw]
  (when (string? raw)
    (cond
      (and (str/starts-with? raw "<") (str/ends-with? raw ">"))
      (let [s (subs raw 1 (dec (count raw)))]
        (cond
          (str/starts-with? s sh-ns) (str "sh:" (subs s (count sh-ns)))
          (str/starts-with? s (iri/vocab "")) (str "kimun:" (subs s (count (iri/vocab ""))))
          :else (let [r (iri/iri->ref iris s)]
                  (if (#{:term :anchor :doc :files :generated :proposition :relation :view} (:kind r))
                    (ref/render r)
                    s))))

      (str/starts-with? raw "_:")
      {:bnode (subs raw 2)}

      (str/starts-with? raw "\"")
      (if-let [[_ lex] (re-matches #"(?s)^\"(.*)\"(?:\^\^<[^>]+>|@[A-Za-z0-9-]+)?$" raw)]
        (try (edn/read-string (str "\"" lex "\""))
             (catch Exception _ lex))
        raw)

      :else raw)))

(defn validate-shapes
  "Validates `db` against its SHACL shapes (`def-type` + direct `sh:NodeShape`)
   using `SemanticEngine/validate`, returning
   `{:engine :conforms :results [{:type \"sh:ValidationResult\" :focus :path
   :value :severity :source-shape :constraint :message}]}`.
   `opts`: `:read-now`, `:shape`, `:engine`, `:grammar-db` (the grammar
   vocabularies, required)."
  ([host db opts] (validate-shapes host db (or (:engine opts) (process/engine)) opts))
  ([host db eng opts]
   (let [g-db (or (:grammar-db opts) (err/raise :rdf/no-grammar "the grammar vocabularies db (`:grammar-db`, kimun.ops.grammar/grammar-db) is required" {}))
         iris (iri/context-iris (update db :contexts #(merge (:contexts g-db) %)))
         data-ttl (data-graph host db opts)
         shapes-ttl (shapes-graph db opts)
         res (engine/validate eng {:text data-ttl :format :turtle} {:text shapes-ttl :format :turtle})]
     {:engine (:engine res)
      :conforms (boolean (:conforms res))
      :results (mapv (fn [r]
                       {:type "sh:ValidationResult"
                        :focus (decode-n3 iris (:focus r))
                        :path (decode-n3 iris (:path r))
                        :value (decode-n3 iris (:value r))
                        :severity (decode-n3 iris (:severity r))
                        :source-shape (decode-n3 iris (:source_shape r))
                        :constraint (decode-n3 iris (:constraint_component r))
                        :message (:message r)})
                     (:results res))})))
