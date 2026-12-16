(ns kimun.typing.members
  "Everything under a concept, for any term of any dialect (tagging is one more
   relational form: class and inheritance). A concept reaches the concepts
   below it by the dotted rule and `rdfs:subClassOf`
   (`kimun.kernel.graph.hierarchy`, the only part Ring 0 knows), by SKOS
   `broader`/`narrower`, transitively, and joins the ones `skos:exactMatch`
   names, in either direction; its members are the A of every `isa`/`rdf:type`
   proposition whose B is one of those concepts. Pure, no I/O."
  (:require [kimun.base.interface.ref :as ref]
            [kimun.graph.interface.hierarchy :as hierarchy]))

(def isa-relations
  "Relations that say `A` is a member of class (or concept) `B`."
  #{"isa" "rdf/type" "vocab.rdf/type"})

(def ^:private narrower-edges
  "`relation → side of the narrower concept`: a concept reaches the ones below
   it through SKOS `broader` (its A) and `narrower` (its B)."
  {"vocab.skos/broader" :a "vocab.skos/narrower" :b})

(def ^:private exact-match
  "The SKOS relation that joins two concepts both ways."
  "vocab.skos/exactMatch")

(defn- term-of
  "The term name of endpoint `x`, or nil when it is not a term."
  [x]
  (when (map? x) (some-> (:term x) str)))

(defn- step
  "`known` plus the concepts one step under (or equal to) any of them in `db`."
  [props hidx terms known]
  (into known
        (concat
         (filter (fn [t] (some #(hierarchy/descends? hidx % false t) known)) terms)
         (for [p props
               :let [a (term-of (:a p)) b (term-of (:b p)) r (:r p)]
               :when (and a b)
               x (cond
                   (= exact-match r) (cond (known a) [b] (known b) [a])
                   (= :a (narrower-edges r)) (when (known b) [a])
                   (= :b (narrower-edges r)) (when (known a) [b]))]
           x))))

(defn concept-closure
  "Every concept of `db` that falls under `concept`, `concept` included (see
   the namespace docstring), as a set of term names."
  [db concept]
  (let [props (:propositions db)
        hidx (hierarchy/db-index db)
        terms (into #{} (comp (mapcat (fn [p] [(term-of (:a p)) (term-of (:b p))])) (remove nil?)) props)]
    (loop [known #{(str concept)}]
      (let [next-known (step props hidx terms known)]
        (if (= next-known known) known (recur next-known))))))

(defn members-under
  "The members of `concept` or of any concept under it in `db`: the A of each
   `isa`/`rdf:type` proposition whose B is in `concept-closure`, as canonical
   references (`kimun.kernel.base.ref/endpoint-ref`), distinct and sorted."
  [db concept]
  (let [concepts (concept-closure db concept)]
    (->> (:propositions db)
         (keep (fn [p]
                 (when (and (contains? isa-relations (:r p))
                            (contains? concepts (term-of (:b p))))
                   (ref/endpoint-ref (:a p)))))
         distinct sort vec)))
