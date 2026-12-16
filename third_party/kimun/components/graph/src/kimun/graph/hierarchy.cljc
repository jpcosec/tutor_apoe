(ns kimun.graph.hierarchy
  "The class hierarchy of a session as `rdfs:subClassOf`
   (docs/v2/drafts/diseno-modelo-semantico-del-grafo.md §5.5, owner's answer 10):
   the parents of a term are the B of every `(rdfs/subClassOf T B)` proposition
   plus, as a CALCULATED rule, the dotted prefix of its name
   (`UI.view.dashboard` -> `UI.view`, principle 1: a name gives a calculated
   fact, never an identity). The dotted rule lives only here; the session
   materializes it as `:calculated` propositions (`calculated-ops`) so it is
   visible, queryable and exported. Transitivity is the reflexive-transitive
   closure `descends?` (the `subclass*` query rule); owlrl gives the rest.
   Pure, no I/O."
  (:refer-clojure :exclude [ancestors])
  (:require [clojure.string :as str]))

(def subclass-relations
  "Relation names that state `A rdfs:subClassOf B` in a session."
  #{"vocab.rdfs/subClassOf" "rdfs/subClassOf"})

(def calculated-by
  "The `:by` of the subClassOf propositions the dotted rule calculates."
  "kimun dotted-hierarchy")

(def calculated-context
  "The context of the subClassOf propositions the dotted rule calculates."
  "kimun.hierarchy")

(def calculated-relation
  "The relation the dotted rule writes."
  "vocab.rdfs/subClassOf")

(defn- term-name
  "The name of term `t` (`{:term s}`, a symbol or a string), or nil."
  [t]
  (cond
    (and (map? t) (contains? t :term)) (some-> (:term t) str)
    (nil? t) nil
    :else (str t)))

(defn dotted-parent
  "The immediate dotted parent of `t`: `\"UI.view.dashboard\"` -> `\"UI.view\"`.
   Nil without a dot or when a segment is empty (`a..b`, leading or trailing dot)."
  [t]
  (when-let [s (term-name t)]
    (let [parts (str/split s #"\." -1)]
      (when (and (< 1 (count parts)) (not-any? str/blank? parts))
        (str/join "." (butlast parts))))))

(def empty-index
  "An index without declared subClassOf facts: only the dotted rule applies."
  {})

(defn index
  "`{child #{parent}}` of the declared subClassOf propositions among `props`
   (both sides terms)."
  [props]
  (reduce (fn [m p]
            (if (and (contains? subclass-relations (:r p))
                     (map? (:a p)) (contains? (:a p) :term)
                     (map? (:b p)) (contains? (:b p) :term))
              (update m (str (:term (:a p))) (fnil conj #{}) (str (:term (:b p))))
              m))
          {}
          props))

(defn db-index
  "`index` of the propositions of the kernel db value `db`."
  [db]
  (index (:propositions db)))

(defn parents
  "The direct parents of `t` under `idx`: the dotted one first, then the
   declared ones sorted, without repeats."
  [idx t]
  (let [s (term-name t)
        d (dotted-parent s)]
    (vec (distinct (concat (when d [d]) (sort (disj (get idx s #{}) s)))))))

(defn ancestors
  "Every ancestor of `t` under `idx`, nearest first (breadth first), each once,
   never `t` itself; safe on cycles. Without declared facts it is the dotted
   chain: `\"UI.view.dashboard\"` -> `[\"UI.view\" \"UI\"]`."
  [idx t]
  (if-let [s (term-name t)]
    (loop [frontier (parents idx s) seen #{s} out []]
      (if (empty? frontier)
        out
        (let [fresh (vec (distinct (remove seen frontier)))
              seen' (into seen fresh)]
          (recur (vec (mapcat #(parents idx %) fresh)) seen' (into out fresh)))))
    []))

(defn descends?
  "True when `t` is `target` or, unless `exact?`, one of its subclasses under
   `idx` (reflexive-transitive closure)."
  [idx target exact? t]
  (let [target (term-name target)
        t (term-name t)]
    (boolean
     (and target t
          (or (= t target)
              (and (not exact?)
                   (not (str/blank? target))
                   (some #(= target %) (ancestors idx t))))))))

(defn- dotted-types
  "Every dotted type name in `db`: keys of `:types` (`def-type`), `:type` of
   `:type-bindings` (`type-of`), and term on side B of `isa` / `rdf:type`."
  [db]
  (let [type-defs (keys (:types db))
        bindings (map :type (vals (:type-bindings db)))
        rdf-types (for [p (:propositions db)
                        :when (contains? #{"isa" "rdf/type" "vocab.rdf/type"} (:r p))
                        :let [b (:b p)]
                        :when (and (map? b) (contains? b :term) (not (:iri b)))]
                    (:term b))]
    (sort (into #{} (filter dotted-parent) (concat type-defs bindings rdf-types)))))

(defn calculated-ops
  "The `:assert` ops of the dotted rule over `db`: one
   `(vocab.rdfs/subClassOf T parent)` per dotted type name (immediate parent only),
   `:how :calculated :by calculated-by` in `calculated-context`, skipping the
   ones `db` already holds."
  [db]
  (let [have (index (:propositions db))]
    (vec (for [t (dotted-types db)
               :let [p (dotted-parent t)]
               :when (not (contains? (get have t) p))]
           {:op :assert :r calculated-relation :a {:term t} :b {:term p}
            :context calculated-context :how :calculated :by calculated-by :at nil}))))
