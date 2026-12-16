(ns kimun.declare.resolve
  "Scoped 4-step lexical name resolution for Ring 1 declarations and queries:
   1. Explicit qualification (`alias/x`, `ctx/x`, or `default-prefix/x`).
   2. Local declaration in current context or explicit `:refer`.
   3. Active `:vocab` context declared on the namespace or query.
   4. Unique match across `:required` contexts, else local `:declare/ambiguous-name`
      error with concrete `:candidates`, else `vocab.canon` fallback."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.graph.interface.literal :as literal]
            [kimun.declare.gate :as gate]
            [sci.core :as sci]))

(def core-symbol-names
  "Public symbol names of `clojure.core` excluded from implicit auto-macro injection
   so requiring RDF/RDFS/SHACL vocabularies never shadows `first`, `rest`, `type`, `and`, etc."
  (into #{} (map name) (keys (ns-publics 'clojure.core))))

(defn load-default-prefixes
  "Builds `{ctx-str prefix-str}` for compiled `vocab.*` contexts in `sources.edn`,
   merged with any explicit `extra` `{ctx-str prefix-str}` mappings."
  ([] (load-default-prefixes nil))
  ([extra]
   (let [base (if-let [u (io/resource "kimun/vocab/sources.edn")]
                (into {}
                      (map (fn [[k _]]
                             (let [p (name k)]
                               [(str "vocab." p) p])))
                      (edn/read-string (slurp u)))
                {})]
     (merge base extra))))

(defn default-prefix-of
  "Derives the default short prefix string for context `ctx-str` using
   `pkg-prefixes`, `vocab.<p>` convention, or its trailing dot segment."
  ([ctx-str] (default-prefix-of ctx-str nil))
  ([ctx-str pkg-prefixes]
   (or (get pkg-prefixes ctx-str)
       (when (gate/vocab-context? ctx-str)
         (subs ctx-str 6))
       (last (str/split (str ctx-str) #"\.")))))

(defn build-scope
  "Constructs a normalized lexical resolution `scope` map for a file or query.
   `opts`: `:context`, `:local` (relation strings), `:local-types` (unqualified
   `def-type` names), `:refer` (`{local target-ctx}`), `:aliases` (`{alias target-ctx}`),
   `:vocab`, `:required` (`{ctx #{names}}`), `:relations` (`{ctx #{rel-names}}`),
   `:pkg-prefixes` (`{ctx prefix}`), and `:active-canon` (`#{name}`)."
  [{:keys [context local local-types refer aliases vocab required relations pkg-prefixes active-canon]}]
  (let [ctx-str (when context (str context))
        vocab-str (when vocab (str vocab))
        req-map (into {} (map (fn [[c ns]] [(str c) (set (map str ns))])) (or required {}))
        rel-map (into {} (map (fn [[c ns]] [(str c) (set (map str ns))])) (or relations req-map))
        ctx-list (distinct (concat (keys req-map) (when vocab-str [vocab-str])))
        prefs (or pkg-prefixes (load-default-prefixes))
        default-prefixes (reduce (fn [m c]
                                   (let [p (default-prefix-of c prefs)]
                                     (if (and (string? p) (not (str/blank? p)))
                                       (update m p (fnil #(conj (vec %) c) []))
                                       m)))
                                 {}
                                 (sort ctx-list))
        default-prefixes (into {} (map (fn [[k cs]] [k (vec (sort (distinct cs)))])) default-prefixes)]
    {:context ctx-str
     :local (set (map str local))
     :local-types (set (map str local-types))
     :refer (into {} (map (fn [[k v]] [(str k) (str v)])) refer)
     :aliases (into {} (map (fn [[k v]] [(str k) (str v)])) aliases)
     :default-prefixes default-prefixes
     :vocab vocab-str
     :required req-map
     :relations rel-map
     :active-canon (set (map str active-canon))}))

(defn resolve-name
  "Resolves symbol or identifier string `sym` within `scope` across 4 lexical steps.
   Returns qualified string `\"ctx/name\"`, unchanged external `\"ns/name\"`, or nil
   when `sym` is a local type or bare local term with no vocabulary match."
  [scope sym]
  (let [s-sym (if (symbol? sym) sym (symbol (str sym)))
        ns-part (namespace s-sym)
        local (name s-sym)
        {:keys [context refer aliases default-prefixes vocab required active-canon]} scope
        local-set (:local scope)
        local-type-set (:local-types scope)]
    (if ns-part
      (cond
        (and context (= ns-part context))
        (str context "/" local)

        (contains? aliases ns-part)
        (str (get aliases ns-part) "/" local)

        (contains? required ns-part)
        (str ns-part "/" local)

        (contains? default-prefixes ns-part)
        (let [cands (get default-prefixes ns-part)]
          (if (== 1 (count cands))
            (str (first cands) "/" local)
            (err/raise :declare/ambiguous-prefix
                       (str "ambiguous prefix `" ns-part "` in context `" context "`: matches "
                            (str/join ", " cands) "; add an explicit `:as` alias")
                       {:prefix ns-part :symbol (str sym) :context context :candidates cands})))

        :else (str sym))
      (cond
        (contains? local-set local)
        (str context "/" local)

        (contains? local-type-set local)
        nil

        (contains? refer local)
        (str (get refer local) "/" local)

        (and vocab (contains? (get required vocab) local))
        (str vocab "/" local)

        :else
        (let [matches (sort (for [[c tset] required
                                  :when (contains? tset local)]
                              c))]
          (cond
            (== 1 (count matches))
            (str (first matches) "/" local)

            (> (count matches) 1)
            (err/raise :declare/ambiguous-name
                       (str "ambiguous unqualified name `" local "` in context `" context
                            "`: defined in " (str/join ", " matches)
                            "; qualify with a prefix or set {:vocab ...}")
                       {:symbol local
                        :context context
                        :candidates (mapv #(str % "/" local) matches)})

            (contains? active-canon local)
            (str "vocab.canon/" local)

            :else nil))))))

(defn scan-local-defs
  "Scans non-ns forms of `text` for bare symbol names defined locally via
   `relation`/`def-relation` (`:local-rels`), `def-type` (`:local-types`), and
   `def`/`defn`/`defmacro` (`:local-defs`)."
  [text]
  (let [scan-ctx (sci/init {:readers literal/tag-reader})
        rdr (sci/reader (str text))
        eof (Object.)
        forms (loop [out []]
                (let [f (try (sci/parse-next scan-ctx rdr {:eof eof})
                             (catch Exception _ eof))]
                  (if (identical? f eof) out (recur (conj out f)))))
        body (remove #(and (seq? %) (= 'ns (first %))) forms)
        rel-decls (into #{}
                        (for [f body
                              :when (and (seq? f)
                                         (contains? #{'relation 'def-relation} (first f))
                                         (symbol? (second f))
                                         (nil? (namespace (second f))))]
                          (name (second f))))
        type-decls (into #{}
                         (for [f body
                               :when (and (seq? f)
                                          (= 'def-type (first f))
                                          (symbol? (second f))
                                          (nil? (namespace (second f))))]
                           (name (second f))))
        defs (into (into rel-decls type-decls)
                   (for [f body
                         :when (and (seq? f)
                                    (contains? #{'def 'defn 'defmacro} (first f))
                                    (symbol? (second f))
                                    (nil? (namespace (second f))))]
                     (name (second f))))]
    {:local-rels rel-decls :local-types type-decls :local-defs defs}))

(def ^:private protected-macro-names
  "String names never shadowed by implicit relation macro injection."
  (into (into #{} (map str) (concat gate/no-local-macro-syms gate/vocabulary-symbols))
        core-symbol-names))

(defn scoped-bindings
  "Computes SCI bindings needed for scoped evaluation from `scope` and `local-defs`:
   - `:implicit-aliases` `{prefix-sym target-ctx-sym}`
   - `:ambiguous-prefixes` `{prefix-str [ctx-str ...]}`
   - `:auto-rels` `{local-str target-ctx-str}` for Step 3 (`:vocab`) & Step 4 (unique)
   - `:ambiguous-rels` `{local-str [\"ctx/name\" ...]}` for relations defined in >=2 required contexts."
  [scope local-defs]
  (let [{:keys [context refer aliases default-prefixes vocab relations]} scope
        local-set (into (set (map str local-defs)) (:local scope))
        refer-set (set (keys refer))
        implicit-aliases (into {}
                               (for [[p cands] default-prefixes
                                     :when (and (== 1 (count cands))
                                                (not (contains? aliases p))
                                                (not= p context)
                                                (re-matches #"^[A-Za-z][A-Za-z0-9._-]*$" p)
                                                (not (contains? #{"clojure.core" "kimun.declare.impl" "kimun.session.impl"} p)))]
                                 [(symbol p) (symbol (first cands))]))
        ambiguous-prefixes (into {}
                                 (for [[p cands] default-prefixes
                                       :when (and (> (count cands) 1)
                                                  (not (contains? aliases p))
                                                  (re-matches #"^[A-Za-z][A-Za-z0-9._-]*$" p)
                                                  (not (contains? #{"clojure.core" "kimun.declare.impl" "kimun.session.impl"} p)))]
                                   [p cands]))
        all-rel-names (into #{} (mapcat val) relations)
        vocab-rels (when vocab (get relations vocab #{}))]
    (reduce (fn [acc r]
              (if (or (contains? local-set r)
                      (contains? refer-set r)
                      (contains? protected-macro-names r))
                acc
                (if (and vocab (contains? vocab-rels r))
                  (assoc-in acc [:auto-rels r] vocab)
                  (let [matches (sort (for [[c rset] relations :when (contains? rset r)] c))]
                    (cond
                      (== 1 (count matches))
                      (assoc-in acc [:auto-rels r] (first matches))

                      (> (count matches) 1)
                      (assoc-in acc [:ambiguous-rels r] (mapv #(str % "/" r) matches))

                      :else acc)))))
            {:implicit-aliases implicit-aliases
             :ambiguous-prefixes ambiguous-prefixes
             :auto-rels {}
             :ambiguous-rels {}}
            (sort all-rel-names))))

(defn auto-rel-prelude
  "SCI macro definitions exposing resolved unqualified `:auto-rels` and ambiguity
   traps for `:ambiguous-rels` in a declaration or session namespace."
  [expand-as-sym ambiguous-sym {:keys [auto-rels ambiguous-rels]}]
  (str/join
   "\n"
   (concat
    (for [[r target-ctx] (sort-by key auto-rels)]
      (str "(defmacro " r " [& args] (" expand-as-sym " '" target-ctx "/" r " &form &env args resolve))"))
    (for [[r cands] (sort-by key ambiguous-rels)]
      (str "(defmacro " r " [& _args] (" ambiguous-sym " &form " (pr-str r) " " (pr-str cands) "))")))))

(defn ambiguous-prefix-prelude
  "SCI macro definitions in temporary namespace `prefix` trapping qualified
   calls `(prefix/r ...)` when `prefix` matches multiple required contexts."
  [ambiguous-prefix-sym prefix cands rels]
  (str/join
   "\n"
   (for [r (sort rels)
         :when (not (contains? protected-macro-names r))]
     (str "(defmacro " r " [& _args] (" ambiguous-prefix-sym " &form " (pr-str prefix) " " (pr-str (str prefix "/" r)) " " (pr-str cands) "))"))))

(defn defined-terms-of
  "Collects all local term names (relations, `def-type` types, and RDF/OWL/Datatype
   classes) declared in context `ctx-str` from `:relations`, `:types`, and `:propositions`."
  [ctx-str {:keys [relations types propositions]}]
  (let [rel-names (set (keys relations))
        type-names (into #{} (map str) (keys types))
        class-names (into #{}
                          (for [p propositions
                                :when (and (contains? #{"vocab.rdf/type" "rdf/type"} (:r p))
                                           (contains? #{"vocab.rdfs/Class" "vocab.owl/Class" "rdfs/Class" "owl/Class" "vocab.rdfs/Datatype"}
                                                      (get-in p [:b :term])))
                                :let [t (get-in p [:a :term])]
                                :when (string? t)
                                :let [slash (.indexOf t "/")]
                                :when (and (not (neg? slash)) (= (subs t 0 slash) (str ctx-str)))]
                            (subs t (inc slash))))]
    (into rel-names (concat type-names class-names))))

(defn arg-form
  "Shared macro argument normalizer across `declare` and `session`. Quotes bare
   symbols unless lexically bound or referring to a user var, resolves scoped names
   via `resolve-name` (4 steps + `vocab.canon` fallback), and walks vectors recursively.
   `opts`: `{:context-sym :referred-helpers :reserved-syms :scope}`."
  [opts env resolver arg]
  (let [{:keys [context-sym referred-helpers reserved-syms scope]} opts]
    (cond
      (vector? arg)
      (mapv #(arg-form opts env resolver %) arg)

      (symbol? arg)
      (if (namespace arg)
        (if-let [resolved (resolve-name scope arg)]
          (list 'quote (symbol resolved))
          (list 'quote arg))
        (let [v (when-not (contains? env arg) (resolver arg))
              user-var? (and v
                             (not (:macro (meta v)))
                             (not (contains? reserved-syms arg))
                             (or (= context-sym (some-> v meta :ns str symbol))
                                 (contains? referred-helpers arg)))]
          (cond
            (or (contains? env arg) user-var?) arg
            :else
            (if-let [resolved (resolve-name scope arg)]
              (list 'quote (symbol resolved))
              (list 'quote arg)))))

      :else arg)))

(defn name-arg-form
  "Like `arg-form`, for vocabulary name positions (`def-type`, `def-plugin`,
   `def-command`, `type-of` type name): a bare symbol bound only to a `fn?` stays
   quoted so `(defn status ...)` does not shadow a command named `status`.
   Resolves scoped names / `vocab.canon` when `:resolve-scope?` is true."
  [{:keys [context-sym referred-helpers reserved-syms scope resolve-scope?]} env resolver arg]
  (if (symbol? arg)
    (if (namespace arg)
      (list 'quote (symbol (or (resolve-name scope arg) (str arg))))
      (let [v (when-not (contains? env arg) (resolver arg))
            non-fn-user-var? (and v
                                  (not (:macro (meta v)))
                                  (not (contains? reserved-syms arg))
                                  (not (fn? @v))
                                  (or (= context-sym (some-> v meta :ns str symbol))
                                      (contains? referred-helpers arg)))]
        (cond
          (or (contains? env arg) non-fn-user-var?) arg
          resolve-scope?
          (if-let [resolved (resolve-name scope arg)]
            (list 'quote (symbol resolved))
            (list 'quote arg))
          :else (list 'quote arg))))
    arg))

(defn expand-shape-val
  "Macro-expands one value inside `(sh/NodeShape ...)` recursively."
  [{:keys [aliases] :as opts} env resolver v]
  (cond
    (map? v)
    {:kimun/shape-map
     (mapv (fn [[mk mv]]
             [(gate/expand-shape-key aliases mk)
              (expand-shape-val opts env resolver mv)])
           v)}

    (vector? v)
    (mapv #(expand-shape-val opts env resolver %) v)

    (symbol? v)
    (cond
      (contains? #{"kimun" "vocab.kimun"} (namespace v))
      (list 'quote {:term (str "urn:kimun:vocab:" (name v)) :iri true})

      (and (= "xsd" (namespace v))
           (contains? literal/datatypes (str "xsd:" (name v))))
      (list 'quote {:term (str "http://www.w3.org/2001/XMLSchema#" (name v)) :iri true})

      :else
      (arg-form opts env resolver v))

    :else v))

(defn expand-projection-spec
  "Macro-expands a `(def-projection Name \"doc\" spec)` spec form, resolving `:class`,
   `:shape`, and `:fields` symbol keys via `resolve-name` while letting `:template`
   and field option maps evaluate."
  [{:keys [scope] :as opts} env resolver spec-form]
  (if-not (map? spec-form)
    spec-form
    (let [q-sym (fn [x]
                  (if (and (symbol? x) (not (contains? env x)))
                    (if-let [resolved (resolve-name scope x)]
                      (list 'quote (symbol resolved))
                      (arg-form opts env resolver x))
                    x))
          fields-form (:fields spec-form)
          fields-out (if (map? fields-form)
                       (into {}
                             (for [[k v] fields-form]
                               [(if (symbol? k)
                                  (or (resolve-name scope k) (str k))
                                  k)
                                v]))
                       fields-form)]
      (cond-> spec-form
        (contains? spec-form :class) (update :class q-sym)
        (contains? spec-form :shape) (update :shape q-sym)
        (contains? spec-form :fields) (assoc :fields fields-out)))))

(defn resolve-query-pattern
  "Resolves `:r`, `:a`, `:b` inside a `(q pattern)` map when `:vocab`, `:requires`,
   or an explicit session `base-scope` is active, using `db` contexts/relations/classes."
  [db base-scope pattern]
  (if-not (and (map? pattern) (or (:vocab pattern) (:requires pattern) base-scope))
    pattern
    (let [ctx-props (group-by :context (:propositions db))
          ctx-rels (group-by :context (vals (:relations db)))
          ctx-names (distinct (concat (keys (:contexts db))
                                      (when-let [v (:vocab pattern)] [(str v)])
                                      (map str (:requires pattern))
                                      (keys (:required base-scope))))
          req-ctxs (if (or (:vocab pattern) (:requires pattern))
                     (distinct (concat (when-let [v (:vocab pattern)] [(str v)])
                                       (map str (:requires pattern))))
                     (keys (:required base-scope)))
          all-defs (into {}
                         (for [c req-ctxs]
                           [c (into (defined-terms-of c {:relations (into {} (map (fn [rel] [(:name rel) rel])) (get ctx-rels c))
                                                         :propositions (get ctx-props c)})
                                    (get-in base-scope [:required c]))]))
          pkg-prefs (into (load-default-prefixes)
                          (keep (fn [[c info]]
                                  (when-let [p (:default-prefix info)]
                                    [c p])))
                          (:contexts db))
          q-scope (build-scope {:context (or (:context base-scope) "kimun.session")
                                :local (:local base-scope)
                                :refer (:refer base-scope)
                                :aliases (:aliases base-scope)
                                :vocab (or (:vocab pattern) (:vocab base-scope))
                                :required all-defs
                                :pkg-prefixes pkg-prefs
                                :active-canon (:active-canon base-scope)})
          ident? (fn [x]
                   (or (symbol? x)
                       (and (string? x)
                            (re-matches #"^[A-Za-z0-9._-]+(?:/[A-Za-z0-9._-]+)?$" x))))
          res-r (fn [x]
                  (if (or (nil? x) (= :_ x) (not (ident? x)))
                    x
                    (let [s (str x)]
                      (if (contains? gate/builtin-relations s)
                        s
                        (or (resolve-name q-scope x) s)))))
          res-node (fn [x]
                     (cond
                       (or (nil? x) (= :_ x)) x
                       (ident? x) (or (resolve-name q-scope x) (str x))
                       (and (map? x) (ident? (:term x)))
                       (assoc x :term (or (resolve-name q-scope (:term x)) (str (:term x))))
                       :else x))]
      (-> pattern
          (dissoc :vocab :requires)
          (cond->
            (contains? pattern :r) (update :r res-r)
            (contains? pattern :a) (update :a res-node)
            (contains? pattern :b) (update :b res-node))))))

