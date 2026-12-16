(ns kimun.rdf.sparql
  "Read-only SPARQL 1.1 queries (SELECT, ASK, CONSTRUCT, DESCRIBE) executed by
   the semantic adapter (`pyoxigraph`) over the deterministic TriG projection of
   `kimun.kernel.graph.db` (`docs/v2/drafts/diseno-modelo-semantico-del-grafo.md`
   §5.7; Principio 8: every answer carries `:looked`)."
  (:require [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.base.interface.ref :as ref]
            [kimun.rdf.engine :as engine]
            [kimun.rdf.iri :as iri]
            [kimun.rdf.process :as process]
            [kimun.rdf.turtle :as turtle]))

(def default-limit
  "Default maximum row count returned by a SPARQL SELECT query."
  1000)

(def ^:private xsd-ns
  "XSD datatype namespace IRI prefix."
  "http://www.w3.org/2001/XMLSchema#")

(def ^:private ref-kinds
  "Reference kinds that render canonically through `kimun.kernel.base.ref/render`."
  #{:term :anchor :doc :files :generated :proposition :relation :view})

(defn- decode-double
  "Parses XSD double lexical string `lex`."
  [lex]
  (case lex
    "NaN" Double/NaN
    "INF" Double/POSITIVE_INFINITY
    "-INF" Double/NEGATIVE_INFINITY
    (try (Double/parseDouble lex)
         (catch Exception _ {:literal lex :datatype "xsd:double"}))))

(defn- map-term
  "Maps an adapter RDF term (`{:iri}`, `{:bnode}`, `{:literal :datatype :lang}`)
   back to a Kimun value under context IRI map `iris`."
  [iris t]
  (cond
    (contains? t :iri)
    (let [s (:iri t)
          r (iri/iri->ref iris s)]
      (cond
        (= :iri (:kind r)) {:iri s}
        (contains? ref-kinds (:kind r)) (ref/render r)
        :else r))

    (contains? t :bnode)
    {:bnode (:bnode t)}

    (contains? t :literal)
    (let [{:keys [literal datatype lang]} t]
      (cond
        (some? lang) {:literal literal :lang lang}
        (nil? datatype) literal
        (= datatype (str xsd-ns "string")) literal
        (= datatype (iri/vocab "keyword")) (keyword literal)
        (= datatype (str xsd-ns "integer")) (try (Long/parseLong literal)
                                                 (catch Exception _ {:literal literal :datatype "xsd:integer"}))
        (= datatype (str xsd-ns "double")) (decode-double literal)
        (= datatype (str xsd-ns "boolean")) (contains? #{"true" "1"} literal)
        (str/starts-with? datatype xsd-ns) {:literal literal :datatype (str "xsd:" (subs datatype (count xsd-ns)))}
        :else {:literal literal :datatype datatype}))

    :else t))

(defn- included-contexts
  "Sorted list of context strings included in the projection of `db` under `only`."
  [db only]
  (->> (concat (keys (:contexts db))
               (map :context (:propositions db))
               (map :context (vals (:relations db))))
       (remove nil?)
       (map str)
       (filter #(or (nil? only) (contains? only %)))
       distinct
       sort
       vec))

(defn query
  "Runs read-only SPARQL `sparql-str` (SELECT, ASK, CONSTRUCT, DESCRIBE) over
   the TriG projection of `db` via `SemanticEngine/sparql`.
   Options:
   - `:contexts`: collection/set of context strings to include (nil = all)
   - `:limit`: positive max row count for SELECT (default 1000)
   - `:engine`: `SemanticEngine` instance (default `(kimun.lib.rdf.process/engine)`)
   Returns `{:form ... :vars/:rows/:boolean/:triples :looked {...}}` (+ `:truncated true`
   when SELECT rows exceed `:limit`)."
  ([db sparql-str] (query db sparql-str {}))
  ([db sparql-str opts]
   (when-not (and (string? sparql-str) (not (str/blank? sparql-str)))
     (err/raise :sparql/query-error "SPARQL query must be a non-blank string" {:query sparql-str}))
   (let [ctx-opt (:contexts opts)
         only (when (some? ctx-opt) (into #{} (map str) ctx-opt))
         limit (or (:limit opts) default-limit)
         _ (when-not (and (integer? limit) (pos? limit))
             (err/raise :sparql/query-error (str "invalid :limit " (pr-str limit) "; expected positive integer") {:limit limit}))
         en (or (:engine opts) (process/engine))
         compiled (turtle/compile-db db (cond-> {:format :trig} only (assoc :contexts only)))
         projected-at (str (java.time.Instant/now))
         contexts-used (included-contexts db only)
         res (try
               (engine/sparql en {:text (:text compiled) :format :trig} sparql-str)
               (catch clojure.lang.ExceptionInfo e
                 (let [{:keys [type message]} (ex-data e)]
                   (case type
                     :semantic/read-only (err/raise :sparql/read-only (or message (ex-message e)) {:query sparql-str})
                     :semantic/query-error (err/raise :sparql/query-error (or message (ex-message e)) {:message (or message (ex-message e)) :query sparql-str})
                     (throw e)))))
         form (keyword (:form res))
         iris (iri/context-iris db)
         looked {:projected-at projected-at
                 :contexts contexts-used
                 :triples (:triples compiled)
                 :engine (:engine res)
                 :lost (count (:lost compiled))}]
     (case form
       :select
       (let [all-rows (vec (:rows res))
             truncated? (> (count all-rows) limit)
             kept (if truncated? (subvec all-rows 0 limit) all-rows)
             mapped-rows (mapv (fn [row]
                                 (into {} (map (fn [[k v]] [(keyword k) (map-term iris v)])) row))
                               kept)]
         (cond-> {:form :select
                  :vars (mapv str (:vars res))
                  :rows mapped-rows
                  :looked looked}
           truncated? (assoc :truncated true)))

       :ask
       {:form :ask
        :boolean (boolean (:boolean res))
        :looked looked}

       (:construct :describe)
       {:form form
        :triples (:triples res)
        :looked looked}

       {:form form
        :result res
        :looked looked}))))
