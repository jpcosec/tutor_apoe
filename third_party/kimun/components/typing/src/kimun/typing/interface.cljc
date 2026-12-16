(ns kimun.typing.interface
  "Public interface of the `typing` component: universal type validation and
   concept membership (members under a concept by the dotted hierarchy, SKOS
   and RDF types). The implementation lives in `kimun.typing.typing` and
   `kimun.typing.members`; callers require only this namespace."
  (:require [kimun.typing.typing :as typing]
            [kimun.typing.members :as members]))

(def isa-relations
  "Relations that say `A` is a member of class (or concept) `B`."
  members/isa-relations)

(defn resolve-texts
  "Resolves `{:ok? :target-kind :selector-key :text :error}` for each typed target in `db`."
  ([host db] (typing/resolve-texts host db))
  ([host db opts] (typing/resolve-texts host db opts)))

(defn validate
  "Validates every type binding in `db`; returns `{:ok? :checked :valid :invalid :results}`."
  ([host db] (typing/validate host db))
  ([host db opts] (typing/validate host db opts)))

(defn concept-closure
  "Every concept of `db` that falls under `concept`, `concept` included, as a set of names."
  [db concept]
  (members/concept-closure db concept))

(defn members-under
  "The members of `concept` or of any concept under it in `db`, as sorted canonical refs."
  [db concept]
  (members/members-under db concept))
