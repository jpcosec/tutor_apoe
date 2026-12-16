(ns kimun.rdf.overlaps
  "Measures lexical and label overlaps across compiled `vocab.*` Clojure
   contexts (`docs/v2/drafts/diseno-modelo-semantico-del-grafo.md` §2; task
   `task-nombres-canonicos-con-skos-y-namespace-por-store`): pure read-only
   analysis returning `[{:key :terms [{:ref :kind :label}] :asserted [...]}]`."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [kimun.graph.interface.literal :as literal])
  (:import [java.text Normalizer Normalizer$Form]))

(def ^:private equivalence-predicates
  "Resolved predicates treated as existing semantic links among overlapping terms."
  #{"vocab.owl/equivalentClass"
    "vocab.owl/equivalentProperty"
    "vocab.skos/exactMatch"
    "vocab.rdfs/subPropertyOf"
    "vocab.rdfs/subClassOf"})

(def ^:private class-markers
  "Resolved `rdf/type` targets marking a term as a class."
  #{"vocab.rdfs/Class" "vocab.owl/Class" "vocab.rdfs/Datatype"})

(defn normalize-key
  "Normalizes string `s`: NFKD decomposition, strip combining marks,
   lowercase ASCII/Unicode, keep `[a-z0-9]` only."
  [s]
  (when (string? s)
    (let [nfkd (Normalizer/normalize s Normalizer$Form/NFKD)
          stripped (str/replace nfkd #"\p{M}+" "")
          lower (str/lower-case stripped)
          clean (str/replace lower #"[^a-z0-9]+" "")]
      (when (not (str/blank? clean)) clean))))

(defn- read-all-forms
  "Reads all EDN forms from string `txt` using Kimun's literal tag readers."
  [txt]
  (let [rdr (java.io.PushbackReader. (java.io.StringReader. (str txt)))
        opts {:eof ::eof
              :default (fn [tag v]
                         (if-let [f (literal/tag-reader tag)]
                           (f v)
                           {::tag tag ::val v}))}]
    (loop [out []]
      (let [f (edn/read opts rdr)]
        (if (= f ::eof) out (recur (conj out f)))))))

(defn- english-label
  "Extracts English string when `v` is a plain string or `#lang/en*` literal map."
  [v]
  (cond
    (string? v) v
    (and (map? v) (string? (:literal v)) (string? (:lang v))
         (let [l (str/lower-case (:lang v))]
           (or (= l "en") (str/starts-with? l "en-"))))
    (:literal v)
    :else nil))

(defn- bnode-sym?
  "True when local name `nm` is a compiled blank node `^_[0-9a-f]{20}$`."
  [nm]
  (boolean (re-matches #"^_[0-9a-f]{20}$" (str nm))))

(defn- resolve-sym
  "Resolves symbol `sym` to `\"vocab.<p>/<local>\"` using `ctx` and `aliases`, or nil."
  [ctx aliases sym]
  (when (symbol? sym)
    (let [ns-part (namespace sym)
          nm (name sym)]
      (cond
        (nil? ns-part) (str ctx "/" nm)
        (contains? aliases ns-part) (str (get aliases ns-part) "/" nm)
        (str/starts-with? ns-part "vocab.") (str sym)
        :else nil))))

(defn- parse-vocab
  "Extracts `{:terms {ref {:ref :kind :label}} :asserted [[a r b] ...]}` from compiled `vocab.<p>` text."
  [prefix txt]
  (let [forms (read-all-forms txt)
        ns-form (first (filter #(and (seq? %) (= 'ns (first %))) forms))
        ctx (str (or (second ns-form) (str "vocab." prefix)))
        aliases (into {}
                      (for [clause (drop 2 ns-form)
                            :when (and (seq? clause) (= :require (first clause)))
                            spec (rest clause)
                            :when (and (vector? spec) (>= (count spec) 3) (= :as (second spec)))]
                        [(str (nth spec 2)) (str (first spec))]))
        rel-defs (into {}
                       (for [f forms
                             :when (and (seq? f) (= 'relation (first f)) (symbol? (second f)))
                             :let [nm (name (second f))
                                   opts (when (map? (nth f 3 nil)) (nth f 3))
                                   k (or (:kind opts) :property)]]
                         [(str ctx "/" nm) k]))]
    (reduce
     (fn [acc f]
       (if-not (and (seq? f) (symbol? (first f)) (not (#{'ns 'relation} (first f))))
         acc
         (let [r (resolve-sym ctx aliases (first f))
               a-sym (second f)
               b-val (nth f 2 nil)
               a-ref (resolve-sym ctx aliases a-sym)
               b-ref (resolve-sym ctx aliases b-val)
               local-a? (and a-ref (str/starts-with? a-ref (str ctx "/"))
                             (not (bnode-sym? (second (str/split a-ref #"/" 2)))))]
           (as-> acc st
             (if local-a?
               (let [existing (get-in st [:terms a-ref])
                     cur-kind (or (:kind existing)
                                  (get rel-defs a-ref)
                                  (cond
                                    (and (= r "vocab.rdf/type") (contains? class-markers b-ref)) :class
                                    (= r "vocab.rdfs/subClassOf") :class
                                    :else :term))]
                 (-> st
                     (assoc-in [:terms a-ref :ref] a-ref)
                     (assoc-in [:terms a-ref :kind] cur-kind)))
               st)
             (if (and local-a? (#{"vocab.rdfs/label" "vocab.skos/prefLabel"} r))
               (if-let [lbl (english-label b-val)]
                 (update-in st [:terms a-ref :label] #(or % lbl))
                 st)
               st)
             (if (and (contains? equivalence-predicates r) a-ref b-ref)
               (update st :asserted conj [a-ref r b-ref])
               st)))))
     {:terms (into {} (map (fn [[ref k]] [ref {:ref ref :kind k :label nil}])) rel-defs)
      :asserted []}
     forms)))

(defn- read-manifest
  "Reads `sources.edn` from `vocab-dir` (or classpath)."
  [vocab-dir]
  (let [f (when vocab-dir (fs/path vocab-dir "sources.edn"))]
    (cond
      (and f (fs/regular-file? f)) (edn/read-string (slurp (str f)))
      :else (when-let [u (io/resource "kimun/vocab/sources.edn")]
              (edn/read-string (slurp u))))))

(defn- read-vocab-text
  "Reads compiled `vocab.<p>` text from `vocab-dir` or classpath."
  [vocab-dir p]
  (let [f (when vocab-dir (fs/path vocab-dir (str p ".clj")))]
    (cond
      (and f (fs/regular-file? f)) (slurp (str f))
      :else (when-let [u (io/resource (str "kimun/vocab/" p ".clj"))]
              (slurp u)))))

(defn compute-overlaps
  "Computes term/label overlaps across compiled `vocab.*` files.
   `opts`: `{:prefixes [...] :vocab-dir path}` (both optional). Returns sorted vector of
   `{:key s :terms [{:ref :kind :label}] :asserted [[a r b] ...]}`."
  ([] (compute-overlaps {}))
  ([opts]
   (let [vdir (or (:vocab-dir opts)
                  (when (fs/directory? "resources/kimun/vocab") "resources/kimun/vocab"))
         manifest (read-manifest vdir)
         all-prefixes (cond
                        manifest (mapv name (sort-by name (keys manifest)))
                        vdir (->> (fs/glob vdir "*.clj")
                                  (map #(first (fs/split-ext (fs/file-name %))))
                                  (remove #(= "canon" %))
                                  sort
                                  vec)
                        :else [])
         prefixes (if-let [req (:prefixes opts)]
                    (let [wanted (set (map name req))]
                      (filterv wanted all-prefixes))
                    all-prefixes)
         parsed (keep (fn [p]
                        (when-let [txt (read-vocab-text vdir p)]
                          (parse-vocab p txt)))
                      prefixes)
         all-terms (apply merge (map :terms parsed))
         all-asserted (vec (distinct (mapcat :asserted parsed)))
         grouped (reduce
                  (fn [acc [ref-str info]]
                    (let [local (second (str/split ref-str #"/" 2))
                          k-local (normalize-key local)
                          k-label (normalize-key (:label info))
                          ks (distinct (remove nil? [k-local k-label]))]
                      (reduce (fn [m k] (update m k (fnil conj #{}) ref-str)) acc ks)))
                  {}
                  all-terms)]
     (->> grouped
          (keep (fn [[k refs]]
                  (let [vocabs (set (map #(first (str/split % #"/" 2)) refs))]
                    (when (>= (count vocabs) 2)
                      (let [ref-set (set refs)
                            terms (->> refs
                                       sort
                                       (mapv (fn [r]
                                               (let [info (get all-terms r)]
                                                 (cond-> {:ref r :kind (:kind info)}
                                                   (:label info) (assoc :label (:label info)))))))
                            asserted (->> all-asserted
                                          (filter (fn [[a _ b]] (and (contains? ref-set a) (contains? ref-set b))))
                                          distinct
                                          (sort-by pr-str)
                                          vec)]
                        {:key k :terms terms :asserted asserted})))))
          (sort-by :key)
          vec))))
