(ns kimun.rdf.iri
  "The IRI rules of the RDF projection (docs/v2/drafts/diseno-modelo-semantico-del-grafo.md
   §3): every thing of kimun's graph gets one IRI, and `iri->ref` reads it back.
   Pure, no I/O.

   | thing                                   | IRI                                          |
   |-----------------------------------------|----------------------------------------------|
   | term `ctx/local`, `ctx` with an `:iri I` | `I` + `local`                                |
   | any other term `t`                      | `urn:kimun:term:<pct t>`                     |
   | other reference (`at:`, `files:`, …)    | `urn:kimun:ref:<pct (ref/render ref)>`       |
   | proposition `id`                        | `urn:kimun:prop:<id>`                        |
   | author `:by`                            | `urn:kimun:agent:<pct by>`                   |
   | context `c`                             | `urn:kimun:context:<pct c>`                  |
   | kimun's own vocabulary                  | `kimun:` = `urn:kimun:vocab:`                |

   `<pct s>` is `s` with every byte of its UTF-8 outside the RFC 3986 unreserved
   set (`A-Z a-z 0-9 - . _ ~`) written `%XX`, upper-case hex. A literal is an RDF
   term `{:lex s}` (an `xsd:string`), `{:lex s :datatype iri}` or `{:lex s :lang tag}`
   (`literal`). An IRI as an RDF term is `{:iri s}`."
  (:require [clojure.string :as str]
            [kimun.base.interface.ref :as ref]
            [kimun.graph.interface.literal :as literal]))

(def namespaces
  "Prefix → namespace IRI of the vocabularies the projection writes."
  {"kimun" "urn:kimun:vocab:"
   "prov"  "http://www.w3.org/ns/prov#"
   "rdf"   "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
   "rdfs"  "http://www.w3.org/2000/01/rdf-schema#"
   "xsd"   "http://www.w3.org/2001/XMLSchema#"})

(defn expand
  "The IRI of the prefixed name `pname` (`\"rdf:type\"`) over `namespaces`; nil
   when its prefix is not one of them."
  [pname]
  (let [i (str/index-of pname ":")]
    (when i
      (when-let [ns-iri (get namespaces (subs pname 0 i))]
        (str ns-iri (subs pname (inc i)))))))

(def ^:private term-prefix "urn:kimun:term:")
(def ^:private ref-prefix "urn:kimun:ref:")
(def ^:private prop-prefix "urn:kimun:prop:")
(def ^:private agent-prefix "urn:kimun:agent:")
(def ^:private context-prefix "urn:kimun:context:")
(def ^:private vocab-prefix "urn:kimun:vocab:")

(defn- unreserved?
  "True when byte `b` (0–255) is an RFC 3986 unreserved character."
  [b]
  (or (<= 65 b 90) (<= 97 b 122) (<= 48 b 57) (contains? #{45 46 95 126} b)))

(defn pct
  "`s` percent-encoded: every UTF-8 byte outside the RFC 3986 unreserved set
   becomes `%XX` (upper-case hex)."
  [s]
  (let [bs (.getBytes (str s) "UTF-8")
        sb (StringBuilder.)]
    (doseq [b bs
            :let [u (bit-and (int b) 0xff)]]
      (if (unreserved? u)
        (.append sb (char u))
        (.append sb (str "%" (str/upper-case (format "%02x" u))))))
    (str sb)))

(defn unpct
  "Inverse of `pct`: decodes every `%XX` of `s` as UTF-8 bytes."
  [s]
  (let [s (str s)
        out (java.io.ByteArrayOutputStream.)]
    (loop [i 0]
      (when (< i (count s))
        (if (and (= \% (.charAt s i)) (<= (+ i 3) (count s)))
          (do (.write out (int (Integer/parseInt (subs s (inc i) (+ i 3)) 16)))
              (recur (+ i 3)))
          (let [bs (.getBytes (str (.charAt s i)) "UTF-8")]
            (.write out bs 0 (alength bs))
            (recur (inc i))))))
    (String. (.toByteArray out) "UTF-8")))

(defn vocab
  "The IRI of kimun's own vocabulary word `w` (`how`, `declared`, …)."
  [w]
  (str vocab-prefix (name w)))

(defn context-iris
  "Context name → namespace IRI of the contexts of `db` that declare one
   (`kimun.kernel.graph.db/contexts`), plus `:store-iri` when `db` declares a
   `store-namespace`."
  [db]
  (cond-> (into {} (keep (fn [[c m]] (when (:iri m) [c (:iri m)]))) (:contexts db))
    (:iri (:store-namespace db)) (assoc :store-iri (:iri (:store-namespace db)))))

(defn term-iri
  "The IRI of term (or relation) name `t` under `iris` (context → namespace
   IRI plus optional `:store-iri`): `ctx/local` with an IRI for `ctx` is that
   IRI + `local`, else `<store-iri><pct t>` when `:store-iri` is set, else
   `urn:kimun:term:<pct t>`."
  [iris t]
  (let [t (str t)
        i (str/index-of t "/")
        ns-iri (when (and i (pos? i) (string? (subs t 0 i)))
                 (get iris (subs t 0 i)))]
    (if (and ns-iri (< (inc i) (count t)))
      (str ns-iri (subs t (inc i)))
      (if-let [s-iri (:store-iri iris)]
        (str s-iri (pct t))
        (str term-prefix (pct t))))))

(defn prop-iri
  "The IRI of proposition `id`."
  [id]
  (str prop-prefix id))

(defn agent-iri
  "The IRI of author `by`."
  [by]
  (str agent-prefix (pct by)))

(defn activity-iri
  "The IRI of a PROV activity of kind `kind` (`\"declare\"`, `\"calculate\"`,
   `\"propose\"`) identified by `id` (`file:line` of a declaration, or the `:by`
   of a calculation or hook): `urn:kimun:activity:<kind>:<pct id>` (decision 24
   onto PROV-O, 2026-12-15)."
  [kind id]
  (str "urn:kimun:activity:" kind ":" (pct id)))

(defn context-iri
  "The IRI of the named graph of context `c`."
  [c]
  (str context-prefix (pct c)))

(defn ref-iri
  "The IRI of the canonical reference string `r` (`at:…`, `files:…`, `doc:…`,
   `generated:…`, `view:…`)."
  [r]
  (str ref-prefix (pct r)))

(defn node-iri
  "The IRI of the normalized proposition endpoint `node` under `iris`, nil for
   a literal: an explicit `#iri` node keeps its IRI verbatim, a term uses
   `term-iri`, a proposition uses `prop-iri`, any other reference uses `ref-iri`
   of `kimun.kernel.base.ref/endpoint-ref`."
  [iris node]
  (when (map? node)
    (cond
      (and (contains? node :term) (:iri node)) (:term node)
      (contains? node :term) (term-iri iris (:term node))
      (contains? node :proposition) (prop-iri (:proposition node))
      :else (some-> (ref/endpoint-ref node) ref-iri))))

(defn- double-lex
  "The XSD lexical form of double `d`."
  [d]
  (cond
    (Double/isNaN d) "NaN"
    (= d Double/POSITIVE_INFINITY) "INF"
    (= d Double/NEGATIVE_INFINITY) "-INF"
    :else (str d)))

(defn literal
  "The RDF literal of a literal node `x`, or nil when it has no rule: a string is
   `{:lex s}`; an integer `xsd:integer`; a double `xsd:double`; a boolean
   `xsd:boolean`; a keyword `\"name\"^^kimun:keyword` (`ns/name` when
   qualified); a typed literal `{:literal :datatype \"xsd:T\"}` its datatype
   (`xsd:string` is a plain string); a text with a language `{:lex :lang}`."
  [x]
  (cond
    (string? x) {:lex x}
    (boolean? x) {:lex (str x) :datatype (expand "xsd:boolean")}
    (integer? x) {:lex (str x) :datatype (expand "xsd:integer")}
    (double? x) {:lex (double-lex x) :datatype (expand "xsd:double")}
    (keyword? x) {:lex (subs (str x) 1) :datatype (vocab "keyword")}
    (and (map? x) (string? (:literal x)) (string? (:lang x))) {:lex (:literal x) :lang (:lang x)}
    (and (map? x) (string? (:literal x)) (string? (:datatype x)))
    (let [raw (:datatype x)
          dt (or (expand raw) (when (literal/iri-str? raw) raw))]
      (cond
        (nil? dt) nil
        (= dt (expand "xsd:string")) {:lex (:literal x)}
        :else {:lex (:literal x) :datatype dt}))
    :else nil))

(defn- strip
  "The rest of `s` after `prefix`, or nil when `s` does not start with it."
  [s prefix]
  (when (str/starts-with? s prefix) (subs s (count prefix))))

(defn iri->ref
  "Reads IRI `s` back (the inverse of the rules above) under `iris` (context →
   namespace IRI, default none): a term or reference as `kimun.kernel.base.ref/parse`
   gives it (`{:kind :term :name …}`, `{:kind :anchor …}`, `{:kind :proposition
   :id …}`), an author `{:kind :agent :by …}`, a context `{:kind :context :name
   …}`, a word of kimun's vocabulary `{:kind :vocab :name …}`, and any other IRI
   `{:kind :iri :iri s}`. With `iris`, the longest namespace IRI that starts
   `s` gives the term `ctx/local`."
  ([s] (iri->ref {} s))
  ([iris s]
   (let [s (str s)]
     (if-let [x (strip s term-prefix)]
       {:kind :term :name (unpct x)}
       (if-let [x (strip s ref-prefix)]
         (ref/parse (unpct x))
         (if-let [x (strip s prop-prefix)]
           {:kind :proposition :id x}
           (if-let [x (strip s agent-prefix)]
             {:kind :agent :by (unpct x)}
             (if-let [x (strip s context-prefix)]
               {:kind :context :name (unpct x)}
               (if-let [x (strip s vocab-prefix)]
                 {:kind :vocab :name x}
                 (let [store-iri (:store-iri iris)
                       ctx-iris (keep (fn [[c i]] (when (string? c) [c i])) iris)]
                   (if-let [[c ns-iri] (->> ctx-iris
                                            (filter (fn [[_ i]] (and (str/starts-with? s i) (< (count i) (count s)))))
                                            (sort-by (fn [[c i]] [(- (count i)) c]))
                                            first)]
                     {:kind :term :name (str c "/" (subs s (count ns-iri)))}
                     (if (and (string? store-iri) (str/starts-with? s store-iri) (< (count store-iri) (count s)))
                       {:kind :term :name (unpct (subs s (count store-iri)))}
                       {:kind :iri :iri s}))))))))))))

(defn disambiguate-prefixes
  "Returns `{prefix-str iri-str}` merging `base-prefixes` with deterministic
   unique `@prefix` assignments for `contexts` (`[{:context c :iri i :default-prefix p?}]`
   or map `{ctx {:iri i ...}}`). Skips entries without `:iri` or already present
   in `base-prefixes` values, and resolves collisions as `p`, `p_2`, `p_3`, ...
   in canonical `[base-prefix iri context]` order."
  [base-prefixes contexts]
  (let [ctx-entries (if (map? contexts)
                      (for [[c info] contexts] (assoc info :context c))
                      contexts)
        existing-iris (set (vals base-prefixes))
        candidates (->> ctx-entries
                        (keep (fn [{:keys [context iri default-prefix]}]
                                (when (and context (string? iri) (not (str/blank? iri))
                                           (not (contains? existing-iris iri)))
                                  (let [ctx-str (str context)
                                        raw (or default-prefix
                                                (when (str/starts-with? ctx-str "vocab.")
                                                  (subs ctx-str 6))
                                                (last (str/split ctx-str #"\.")))]
                                    (when (and (string? raw) (re-matches #"^[A-Za-z][A-Za-z0-9_-]*$" raw))
                                      [raw iri ctx-str])))))
                        (sort))]
    (first
     (reduce (fn [[acc used-iris] [base iri _ctx]]
               (if (contains? used-iris iri)
                 [acc used-iris]
                 (let [p (first (drop-while #(contains? acc %)
                                            (cons base (map #(str base "_" %) (iterate inc 2)))))]
                   [(assoc acc p iri) (conj used-iris iri)])))
             [base-prefixes existing-iris]
             candidates))))
