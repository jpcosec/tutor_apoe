(ns kimun.rdf.vocab
  "Deterministic pure compiler of RDF triples (Turtle or RDF/XML parsed by
   `SemanticEngine/triples`) into a Clojure declaration context `vocab.<prefix>`.

   Separates properties (`rdf:type` in the 12 RDF/OWL property classes) into
   `(relation <local> \"<doc>\" {:kind :object|:datatype|:annotation|:property})`
   and classes/individuals into terms with propositions under R/A/B. Collapses
   well-formed `rdf:List` chains into Clojure vectors (`:collection`), names
   acyclic blank nodes canonically as `_<20 hex>` by sorted `[p o]` hash,
   uses `#xsd/` / `#lang/` / `#typed` for literals and `#iri` for IRIs outside
   compiled vocabularies, and categorizes every triple that cannot be emitted in
   `:lost` with its source triple so roundtrip checks verify zero silent loss."
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.graph.interface.literal :as literal]
            [kimun.graph.interface.types :as types]))

(def compiler-version
  "Compiler signature written into compiled vocabulary `ns` metadata."
  "kimun vocab compile 1")

(def ^:private rdf-ns "http://www.w3.org/1999/02/22-rdf-syntax-ns#")
(def ^:private rdfs-ns "http://www.w3.org/2000/01/rdf-schema#")
(def ^:private owl-ns "http://www.w3.org/2002/07/owl#")
(def ^:private xsd-ns "http://www.w3.org/2001/XMLSchema#")

(def ^:private iri-rdf-type (str rdf-ns "type"))
(def ^:private iri-rdf-first (str rdf-ns "first"))
(def ^:private iri-rdf-rest (str rdf-ns "rest"))
(def ^:private iri-rdf-nil (str rdf-ns "nil"))
(def ^:private iri-rdfs-comment (str rdfs-ns "comment"))
(def ^:private iri-rdfs-label (str rdfs-ns "label"))

(def ^:private object-property-classes
  "RDF/OWL classes whose instances require `:object` `:kind`."
  #{(str owl-ns "ObjectProperty")
    (str owl-ns "TransitiveProperty")
    (str owl-ns "SymmetricProperty")
    (str owl-ns "AsymmetricProperty")
    (str owl-ns "ReflexiveProperty")
    (str owl-ns "IrreflexiveProperty")
    (str owl-ns "InverseFunctionalProperty")})

(def ^:private datatype-property-classes
  "OWL class whose instances require `:datatype` `:kind`."
  #{(str owl-ns "DatatypeProperty")})

(def ^:private annotation-property-classes
  "OWL class whose instances require `:annotation` `:kind`."
  #{(str owl-ns "AnnotationProperty")})

(def ^:private generic-property-classes
  "RDF/OWL property classes defaulting to `:property` `:kind`."
  #{(str rdf-ns "Property")
    (str owl-ns "FunctionalProperty")
    (str owl-ns "OntologyProperty")})

(def property-class-iris
  "All 12 RDF/OWL classes that identify a property IRI."
  (into #{} (concat object-property-classes
                    datatype-property-classes
                    annotation-property-classes
                    generic-property-classes)))

(def ^:private shadowed-relation-syms
  "Local relation names that are Clojure specials or DSL vocabulary words, so
   propositions using them inside their own file emit `(assert-prop ns/name …)`."
  #{"relation" "def-relation" "assert-prop" "at" "files" "generated" "reading"
    "def-type" "type-of" "def-plugin" "def-command" "def-view" "def-hook"
    "q" "d-q" "d-pull" "d-schema" "d-backend" "about" "about-path" "terms"
    "typed" "types" "plugins" "commands" "relations" "views" "summary" "help"
    "def" "do" "if" "let" "fn" "quote" "var" "recur" "loop" "throw" "try"
    "catch" "finally" "new" "." "set!" "defmacro" "defn" "ns" "nil" "true" "false"})

(def ^:private local-symbol-re
  "Regex of valid local names for unescaped Clojure symbols `alias/local`."
  #"[A-Za-z_][A-Za-z0-9_.\-]*")

(defn valid-local?
  "True when `local` is safe to emit as a Clojure symbol name in `alias/local`."
  [local]
  (boolean
   (and (string? local)
        (re-matches local-symbol-re local)
        (not (str/ends-with? local "."))
        (not (str/includes? local ".."))
        (not (contains? #{"nil" "true" "false"} local)))))

(defn- sha256-hex20
  "First 20 lowercase hex digits of SHA-256 of UTF-8 string `s`."
  [s]
  (let [md (java.security.MessageDigest/getInstance "SHA-256")
        bs (.digest md (.getBytes (str s) "UTF-8"))]
    (apply str (map #(format "%02x" (bit-and % 0xff)) (take 10 bs)))))

(defn- canon-string
  "Canonical printable representation matching `kimun.kernel.base.canon` for
   strings, keywords, booleans, vectors, maps, sets, and nil."
  [v]
  (cond
    (nil? v) "nil"
    (true? v) "true"
    (false? v) "false"
    (string? v) (pr-str v)
    (keyword? v) (pr-str v)
    (symbol? v) (pr-str v)
    (integer? v) (str v)
    (map? v) (let [es (->> v
                           (map (fn [[k val]] [(canon-string k) (canon-string val)]))
                           (sort-by first compare))]
               (str "{" (str/join " " (map (fn [[k val]] (str k " " val)) es)) "}"))
    (set? v) (str "#{" (str/join " " (sort compare (map canon-string v))) "}")
    (or (vector? v) (seq? v)) (str "[" (str/join " " (map canon-string v)) "]")
    :else (pr-str v)))

(defn- term-kind
  "Keyword tag of JSON RDF term `t`: `:iri`, `:bnode`, or `:literal`."
  [t]
  (cond
    (contains? t :iri) :iri
    (contains? t :bnode) :bnode
    :else :literal))

(defn- split-iri
  "Matches IRI `s` against `(known-vocabs)` (preferring `own-prefix` and
   longest namespace IRI prefix), returning `{:prefix p :ns ns-iri :local l}`
   or nil."
  [known-vocabs s]
  (when (string? s)
    (->> known-vocabs
         (filter (fn [[ns-iri _]] (str/starts-with? s ns-iri)))
         (sort-by (comp count key) >)
         (some (fn [[ns-iri p]]
                 (let [local (subs s (count ns-iri))]
                   (when (valid-local? local)
                     {:prefix p :ns ns-iri :local local})))))))

(defn- english?
  "True when literal term `t` has an English language tag (`en` or `en-*`)."
  [t]
  (when-let [lang (:lang t)]
    (or (= "en" (str/lower-case lang))
        (str/starts-with? (str/lower-case lang) "en-"))))

(defn- choose-docstring
  "Selects docstring for property `iri` from `rdfs:comment` (prefer `@en`),
   else `rdfs:label` (prefer `@en`), else `iri` itself."
  [iri by-subj]
  (let [ts (get by-subj iri)
        lit-text (fn [pred]
                   (let [vals (keep (fn [t]
                                      (when (and (= pred (get-in t [:p :iri]))
                                                 (= :literal (term-kind (:o t))))
                                        (:o t)))
                                    ts)]
                     (when (seq vals)
                       (or (some #(when (english? %) (:literal %)) vals)
                           (:literal (first vals))))))
        candidate (or (lit-text iri-rdfs-comment)
                      (lit-text iri-rdfs-label))]
    (if (and (string? candidate) (not (str/blank? candidate)))
      candidate
      iri)))

(defn- classify-properties
  "Identifies all properties declared inside `own-iri` with valid Clojure
   symbol local names, returning `{:relations {iri {:local :doc :kind}} :conflicts [...]}`."
  [triples own-iri]
  (let [by-subj (group-by #(get-in % [:s :iri]) triples)
        type-sets (reduce (fn [acc t]
                            (if (and (= iri-rdf-type (get-in t [:p :iri]))
                                     (contains? (:s t) :iri)
                                     (contains? (:o t) :iri))
                              (update acc (get-in t [:s :iri]) (fnil conj #{}) (get-in t [:o :iri]))
                              acc))
                          {}
                          triples)]
    (reduce-kv
     (fn [acc iri types]
       (if (and (str/starts-with? iri own-iri)
                (some property-class-iris types)
                (valid-local? (subs iri (count own-iri))))
         (let [obj? (some object-property-classes types)
               dt? (some datatype-property-classes types)
               ann? (some annotation-property-classes types)
               conflict? (and obj? dt?)
               kind (cond
                      conflict? :property
                      obj? :object
                      dt? :datatype
                      ann? :annotation
                      :else :property)
               entry {:local (subs iri (count own-iri))
                      :doc (choose-docstring iri by-subj)
                      :kind kind}]
           (cond-> (assoc-in acc [:relations iri] entry)
             conflict?
             (update :conflicts conj
                     {:what :property-kind-conflict
                      :id iri
                      :reason "declared as both ObjectProperty and DatatypeProperty; compiled as :property"})))
         acc))
     {:relations {} :conflicts []}
     type-sets)))

(defn- collapse-lists
  "Finds well-formed `rdf:List` chains backed by singly-referenced blank nodes
   with exactly `rdf:first` and `rdf:rest`. Returns `{:lists {bnode-id vec} :consumed-indices #{...}}`."
  [triples]
  (let [indexed (map-indexed vector triples)
        by-bnode (reduce (fn [m [i t]]
                           (if-let [bid (get-in t [:s :bnode])]
                             (update m bid (fnil conj []) [i t])
                             m))
                         {}
                         indexed)
        in-counts (reduce (fn [m t]
                            (if-let [bid (get-in t [:o :bnode])]
                              (update m bid (fnil inc 0))
                              m))
                          {}
                          triples)
        nonlist-subj? (reduce (fn [s t]
                                (if-let [bid (get-in t [:s :bnode])]
                                  (let [p (get-in t [:p :iri])]
                                    (if (or (= p iri-rdf-first) (= p iri-rdf-rest))
                                      s
                                      (conj s bid)))
                                  s))
                              #{}
                              triples)
        cons-cell (fn [bid]
                    (let [entries (get by-bnode bid)]
                      (when (and (= 2 (count entries))
                                 (= 1 (get in-counts bid 0))
                                 (not (contains? nonlist-subj? bid)))
                        (let [[[i1 t1] [i2 t2]] entries
                              p1 (get-in t1 [:p :iri])
                              p2 (get-in t2 [:p :iri])]
                          (cond
                            (and (= p1 iri-rdf-first) (= p2 iri-rdf-rest))
                            {:first-o (:o t1) :rest-o (:o t2) :indices [i1 i2]}

                            (and (= p1 iri-rdf-rest) (= p2 iri-rdf-first))
                            {:first-o (:o t2) :rest-o (:o t1) :indices [i1 i2]})))))
        list-heads (set (for [t triples
                              :let [p (get-in t [:p :iri])
                                    bid (get-in t [:o :bnode])]
                              :when (and bid (not= p iri-rdf-rest))]
                          bid))
        walk-chain (fn walk [head]
                     (loop [cur {:bnode head}
                            seen #{}
                            elems []
                            idxs #{}]
                       (cond
                         (= iri-rdf-nil (:iri cur))
                         {:elems elems :indices idxs}

                         (and (contains? cur :bnode)
                              (not (contains? seen (:bnode cur))))
                         (let [bid (:bnode cur)]
                           (when-let [{:keys [first-o rest-o indices]} (cons-cell bid)]
                             (recur rest-o
                                    (conj seen bid)
                                    (conj elems first-o)
                                    (into idxs indices))))

                         :else nil)))]
    ;; Also resolve nested lists whose head appears as rdf:first of an outer list.
    (loop [candidates list-heads
           resolved {}
           consumed #{}]
      (let [fresh (keep (fn [bid]
                          (when-not (contains? resolved bid)
                            (when-let [res (walk-chain bid)]
                              [bid res])))
                        candidates)]
        (if (empty? fresh)
          ;; Keep only heads actually reachable as an object or inside another resolved list.
          (let [nested-heads (set (for [[_ {:keys [elems]}] resolved
                                        el elems
                                        :when (contains? el :bnode)
                                        :when (contains? resolved (:bnode el))]
                                    (:bnode el)))
                expand-el (fn expand-el [el]
                            (if-let [bid (:bnode el)]
                              (if-let [{:keys [elems]} (get resolved bid)]
                                {:list (mapv expand-el elems)}
                                el)
                              el))
                lists (into {} (for [[bid {:keys [elems]}] resolved
                                     :when (or (contains? list-heads bid)
                                               (contains? nested-heads bid))]
                                 [bid (mapv expand-el elems)]))]
            {:lists lists :consumed consumed})
          (let [next-resolved (into resolved fresh)
                next-consumed (into consumed (mapcat (comp :indices second) fresh))
                next-cands (into candidates
                                 (for [[_ {:keys [elems]}] fresh
                                       el elems
                                       :let [bid (:bnode el)]
                                       :when bid]
                                   bid))]
            (recur next-cands next-resolved next-consumed)))))))

(defn- extract-bnode-deps
  "Returns all blank node ids referenced inside expanded object `o`."
  [o]
  (cond
    (contains? o :bnode) #{(:bnode o)}
    (contains? o :list) (into #{} (mapcat extract-bnode-deps) (:list o))
    :else #{}))

(defn- canon-node-value
  "Normalized canonical data value representing object `o` with resolved nested
   bnode names `bnames`, used when computing parent blank node hashes."
  [o bnames]
  (cond
    (contains? o :iri) {:term (:iri o) :iri true}
    (contains? o :bnode) {:term (get bnames (:bnode o))}
    (contains? o :list) (mapv #(canon-node-value % bnames) (:list o))
    :else
    (cond
      (:lang o) {:literal (:literal o) :lang (:lang o)}
      (:datatype o)
      (let [dt (:datatype o)]
        (if (= dt (str xsd-ns "string"))
          (:literal o)
          {:literal (:literal o) :datatype dt}))
      :else (:literal o))))

(defn- name-bnodes
  "Computes canonical `_<20 hex>` names for acyclic blank nodes from SHA-256 of
   `canon` of sorted `[p o]` pairs (disambiguating structurally-identical blank
   nodes deterministically by incoming `(s p)` context); marks cyclic blank nodes.
   Returns `{:names {bnode-id \"_<20hex>\"} :cyclic #{bnode-id ...}}`."
  [expanded-triples]
  (let [by-subj (group-by #(get-in % [:s :bnode])
                          (filter #(contains? (:s %) :bnode) expanded-triples))
        all-bnodes (into (set (keys by-subj))
                         (mapcat (fn [t] (extract-bnode-deps (:o t))) expanded-triples))
        deps-of (into {} (map (fn [bid]
                                [bid (into #{} (mapcat #(extract-bnode-deps (:o %))) (get by-subj bid))]))
                      all-bnodes)
        incoming-of (reduce (fn [m t]
                              (let [s (:s t)
                                    p-iri (get-in t [:p :iri])]
                                (reduce (fn [acc bid]
                                          (update acc bid (fnil conj []) [s p-iri]))
                                        m
                                        (extract-bnode-deps (:o t)))))
                            {}
                            expanded-triples)
        state (atom {:visiting #{} :done {} :pairs {} :order [] :cyclic #{}})]
    (letfn [(visit [bid]
              (let [{:keys [visiting done cyclic]} @state]
                (cond
                  (contains? done bid) [:ok (get done bid)]
                  (contains? cyclic bid) [:cycle]
                  (contains? visiting bid)
                  (do (swap! state update :cyclic conj bid) [:cycle])
                  :else
                  (do
                    (swap! state update :visiting conj bid)
                    (let [dep-results (mapv visit (sort (get deps-of bid #{})))
                          has-cycle? (some #(= :cycle (first %)) dep-results)]
                      (swap! state update :visiting disj bid)
                      (if has-cycle?
                        (do (swap! state update :cyclic conj bid) [:cycle])
                        (let [done-map (:done @state)
                              pairs (->> (get by-subj bid)
                                         (map (fn [t] [(get-in t [:p :iri])
                                                       (canon-node-value (:o t) done-map)]))
                                         (map (fn [[p o]] [(canon-string [{:term p :iri true} o]) [p o]]))
                                         (sort-by first compare)
                                         (mapv second))
                              nm (str "_" (sha256-hex20 (canon-string pairs)))]
                          (swap! state (fn [st]
                                         (-> st
                                             (assoc-in [:done bid] nm)
                                             (assoc-in [:pairs bid] pairs)
                                             (update :order conj bid))))
                          [:ok nm])))))))]
      (doseq [bid (sort all-bnodes)]
        (visit bid))
      (let [{:keys [done pairs order cyclic]} @state
            raw-groups (group-by #(get done %) order)
            colliding-bids (into #{} (mapcat (fn [[_ bs]] (when (< 1 (count bs)) bs))) raw-groups)]
        (if (empty? colliding-bids)
          {:names done :cyclic cyclic}
          (let [parent-sig (fn parent-sig [base-names s depth]
                             (cond
                               (contains? s :iri) [:iri (:iri s)]
                               (contains? s :bnode)
                               (let [pbid (:bnode s)]
                                 (if (>= depth 4)
                                   [:bnode (get base-names pbid)]
                                   [:bnode (get base-names pbid)
                                    (vec (sort (for [[ps pp] (get incoming-of pbid)]
                                                 [(parent-sig base-names ps (inc depth)) pp])))]))
                               :else [:lit (str s)]))
                incoming-sig (fn [base-names bid]
                               (vec (sort (for [[ps pp] (get incoming-of bid)]
                                            [(parent-sig base-names ps 0) pp]))))
                disambiguate-pass
                (fn [cur-names]
                  (reduce
                   (fn [m bid]
                     (let [re-pairs (->> (get by-subj bid)
                                         (map (fn [t] [(get-in t [:p :iri])
                                                       (canon-node-value (:o t) m)]))
                                         (map (fn [[p o]] [(canon-string [{:term p :iri true} o]) [p o]]))
                                         (sort-by first compare)
                                         (mapv second))]
                       (if (contains? colliding-bids bid)
                         (let [sig (incoming-sig done bid)
                               base (get done bid)
                               siblings (get raw-groups base)
                               same-sig-count (->> siblings
                                                   (take-while #(not= % bid))
                                                   (filter #(= sig (incoming-sig done %)))
                                                   count)
                               nm (str "_" (sha256-hex20 (canon-string [re-pairs sig same-sig-count])))]
                           (assoc m bid nm))
                         (let [nm (str "_" (sha256-hex20 (canon-string re-pairs)))]
                           (assoc m bid nm)))))
                   {}
                   order))
                final-names (disambiguate-pass (disambiguate-pass done))]
            {:names final-names :cyclic cyclic}))))))

(defn- valid-lit?
  "True when checked literal map `m` passes `kimun.kernel.graph.literal/check`."
  [m]
  (err/rescue (fn [_] false) (literal/check m) true))

(defn- format-literal
  "Formats an RDF literal term into Clojure syntax (`pr-str`, `#lang/...`,
   `#xsd/...`, or `#typed [...]`) without introducing runtime parsing errors."
  [t]
  (let [lex (:literal t)
        lang (:lang t)
        dt (:datatype t)]
    (cond
      lang
      (if (valid-lit? {:literal lex :lang lang})
        (str "#lang/" lang " " (pr-str lex))
        (str "#typed [" (pr-str lex) " " (pr-str (str rdf-ns "langString")) "]"))

      (or (nil? dt) (= dt (str xsd-ns "string")))
      (pr-str lex)

      (str/starts-with? dt xsd-ns)
      (let [short-dt (str "xsd:" (subs dt (count xsd-ns)))]
        (if (and (contains? literal/datatypes short-dt)
                 (valid-lit? {:literal lex :datatype short-dt}))
          (str "#xsd/" (subs dt (count xsd-ns)) " " (pr-str lex))
          (str "#typed [" (pr-str lex) " " (pr-str dt) "]")))

      :else
      (str "#typed [" (pr-str lex) " " (pr-str dt) "]"))))

(defn- format-node
  "Formats expanded node `x` for Clojure declaration source, recording any
   external vocabulary prefix needed in `used-vocabs!`."
  [x own-iri vocabs bnames used-vocabs!]
  (cond
    (contains? x :list)
    (str "[" (str/join " " (map #(format-node % own-iri vocabs bnames used-vocabs!) (:list x))) "]")

    (contains? x :bnode)
    (get bnames (:bnode x))

    (contains? x :iri)
    (let [iri (:iri x)
          m (split-iri vocabs iri)]
      (if m
        (if (= own-iri (:ns m))
          (str "vocab." (:prefix m) "/" (:local m))
          (do (swap! used-vocabs! conj (:prefix m))
              (str (:prefix m) "/" (:local m))))
        (str "#iri " (pr-str iri))))

    :else
    (format-literal x)))

(defn- invalid-iri-in
  "Returns the first invalid IRI string (empty, whitespace, or relative) inside
   expanded node `x` (including `#iri` and `#typed` datatype positions), or nil."
  [vocabs x]
  (cond
    (contains? x :list)
    (some #(invalid-iri-in vocabs %) (:list x))

    (contains? x :iri)
    (let [iri (:iri x)]
      (when-not (or (split-iri vocabs iri) (literal/iri-str? iri))
        iri))

    (contains? x :datatype)
    (let [dt (:datatype x)]
      (when-not (literal/iri-str? dt)
        dt))

    :else nil))

(defn- rab-loss
  "Returns `[category reason]` if triple cannot be emitted under R/A/B or has an
   unrepresentable empty/non-absolute IRI, or nil."
  [vocabs t pred-kind]
  (let [s (:s t)
        s-kind (term-kind s)
        o (:o t)
        o-lit? (and (not (contains? o :list)) (= :literal (term-kind o)))]
    (cond
      (= :literal s-kind)
      [:literal-subject "subject is a literal; a proposition subject must be a resource"]

      (nil? pred-kind)
      [:external-undeclared-predicate
       (str "predicate " (get-in t [:p :iri]) " is not a declared relation in this ontology or compiled vocabularies")]

      (invalid-iri-in vocabs s)
      [:invalid-iri
       (str "subject IRI " (pr-str (invalid-iri-in vocabs s)) " is empty or not an absolute IRI")]

      (invalid-iri-in vocabs o)
      [:invalid-iri
       (str "object IRI " (pr-str (invalid-iri-in vocabs o)) " is empty or not an absolute IRI")]

      (and (= :object pred-kind) o-lit?)
      [:object-with-literal
       (str ":object relation " (get-in t [:p :iri]) " cannot take a literal object")]

      (and (= :datatype pred-kind) (not o-lit?))
      [:datatype-with-non-literal
       (str ":datatype relation " (get-in t [:p :iri]) " requires a literal object")]

      (and (= :annotation pred-kind) (not o-lit?))
      [:annotation-with-non-literal
       (str ":annotation relation " (get-in t [:p :iri]) " requires a literal object")]

      :else nil)))

(defn- edn-read-opts
  "EDN reader options supporting `#xsd/*`, `#lang/*`, `#typed`, and `#iri` tags."
  []
  {:eof ::eof
   :default (fn [tag v]
              (if-let [f (literal/tag-reader tag)]
                (f v)
                v))})

(defn read-declared-relations
  "Reads compiled vocabulary Clojure text `clj-text`, returning map
   `{full-iri {:prefix p :local l :kind k}}` of its declared `(relation ...)` forms."
  [clj-text]
  (let [rdr (java.io.PushbackReader. (java.io.StringReader. (str clj-text)))
        opts (edn-read-opts)
        ns-form (edn/read opts rdr)]
    (when (and (seq? ns-form) (= 'ns (first ns-form)))
      (let [ctx-sym (second ns-form)
            ctx-str (str ctx-sym)
            prefix (if (str/starts-with? ctx-str "vocab.") (subs ctx-str 6) ctx-str)
            attr (first (filter map? (drop 2 ns-form)))
            base-iri (:iri attr)]
        (if-not (string? base-iri)
          {}
          (loop [rels {}]
            (let [form (edn/read opts rdr)]
              (if (identical? form ::eof)
                rels
                (if (and (seq? form) (= 'relation (first form)) (symbol? (second form)))
                  (let [[_ r _doc rel-opts] form
                        local (name r)
                        kind (if (and (map? rel-opts) (contains? rel-opts :kind)) (:kind rel-opts) :property)]
                    (recur (assoc rels (str base-iri local) {:prefix prefix :local local :kind kind})))
                  (recur rels))))))))))

(defn compile-vocab
  "Compiles RDF `triples` (`[{\"s\" T \"p\" T \"o\" T} …]`) into a deterministic
   `vocab.<prefix>` Clojure context. Returns:
   `{:source-text s :ns \"vocab.<p>\" :iri iri :relations [...] :propositions n :lost [...]}`."
  [triples {:keys [prefix iri doc source source-sha256 url author compiler known-vocabs known-relations]}]
  (when (or (str/blank? prefix) (str/blank? iri))
    (err/raise :vocab/bad-args "compile-vocab requires non-blank :prefix and :iri" {:prefix prefix :iri iri}))
  (let [ns-name (str "vocab." prefix)
        vocabs (assoc (or known-vocabs {}) iri prefix)
        {:keys [relations conflicts]} (classify-properties triples iri)
        {:keys [lists consumed]} (collapse-lists triples)
        expand-o (fn [o]
                   (if-let [bid (:bnode o)]
                     (if-let [lst (get lists bid)] {:list lst} o)
                     o))
        remaining-indexed (for [[i t] (map-indexed vector triples)
                                :when (not (contains? consumed i))]
                            (assoc t :o (expand-o (:o t))))
        {:keys [names cyclic]} (name-bnodes remaining-indexed)
        cyclic-triple? (fn [t]
                         (or (contains? cyclic (get-in t [:s :bnode]))
                             (some cyclic (extract-bnode-deps (:o t)))))
        own-rels-by-iri (into {} (map (fn [[r-iri info]]
                                        [r-iri {:prefix prefix :local (:local info) :kind (:kind info)}]))
                              relations)
        all-rels (merge (or known-relations {}) own-rels-by-iri)
        used-vocabs! (atom #{})
        prop-forms! (atom #{})
        lost! (atom (vec conflicts))]
    ;; Record cyclic blank node triples first; reconstruct original non-expanded triple list.
    (doseq [[i t] (map-indexed vector triples)
            :when (not (contains? consumed i))
            :let [t-exp (assoc t :o (expand-o (:o t)))]]
      (if (cyclic-triple? t-exp)
        (swap! lost! conj {:what :bnode-cycle
                           :id (or (get-in t [:s :bnode]) (some identity (extract-bnode-deps (:o t))))
                           :reason "cyclic blank node reference cannot be named bottom-up"
                           :triple t})
        (let [p-iri (get-in t [:p :iri])
              rel-info (get all-rels p-iri)
              loss (rab-loss vocabs t-exp (:kind rel-info))]
          (if loss
            (let [[cat reason] loss]
              (swap! lost! conj {:what cat
                                 :id (str p-iri)
                                 :reason reason
                                 :triple t}))
            (let [a-str (format-node (:s t) iri vocabs names used-vocabs!)
                  b-str (format-node (:o t-exp) iri vocabs names used-vocabs!)
                  r-prefix (:prefix rel-info)
                  r-local (:local rel-info)
                  call-form (if (= prefix r-prefix)
                              (if (contains? shadowed-relation-syms r-local)
                                (str "(assert-prop vocab." prefix "/" r-local " " a-str " " b-str ")")
                                (str "(" r-local " " a-str " " b-str ")"))
                              (do (swap! used-vocabs! conj r-prefix)
                                  (str "(" r-prefix "/" r-local " " a-str " " b-str ")")))]
              (swap! prop-forms! conj {:sort-key (str a-str "\u0000" call-form)
                                       :line call-form}))))))
    (let [sorted-reqs (->> @used-vocabs!
                           (remove #{prefix})
                           sort
                           (mapv (fn [q] (str "[vocab." q " :as " q "]"))))
          sorted-rels (->> (vals relations)
                           (sort-by :local))
          sorted-props (->> @prop-forms!
                            (sort-by :sort-key)
                            (mapv :line))
          ns-doc (or doc author (str "Vocabulary " prefix))
          meta-map (cond-> (str "{:iri " (pr-str iri))
                     source (str " :source " (pr-str source))
                     source-sha256 (str " :source-sha256 " (pr-str source-sha256))
                     true (str " :compiler " (pr-str (or compiler compiler-version)))
                     true (str " :how :observed")
                     author (str " :by " (pr-str author))
                     (and url source-sha256) (str " :origin " (pr-str (str "compilado desde " url " " source-sha256)))
                     true (str "}"))
          ns-block (if (seq sorted-reqs)
                     (str "(ns " ns-name "\n  " (pr-str ns-doc) "\n  " meta-map "\n  (:require " (str/join "\n            " sorted-reqs) "))")
                     (str "(ns " ns-name "\n  " (pr-str ns-doc) "\n  " meta-map ")"))
          rel-lines (mapv (fn [{:keys [local doc kind]}]
                            (if (= :property kind)
                              (str "(relation " local " " (pr-str doc) ")")
                              (str "(relation " local " " (pr-str doc) " {:kind " kind "})")))
                          sorted-rels)
          sections (cond-> [ns-block]
                     (seq rel-lines) (into [""] )
                     (seq rel-lines) (into rel-lines)
                     (seq sorted-props) (into [""])
                     (seq sorted-props) (into sorted-props))
          source-text (str (str/join "\n" sections) "\n")]
      {:source-text source-text
       :ns ns-name
       :iri iri
       :relations (vec sorted-rels)
       :propositions (count sorted-props)
       :lost (vec (sort-by (juxt (comp str :what) (comp str :id)) @lost!))})))
