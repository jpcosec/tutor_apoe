(ns kimun.scxml.interface
  "Public interface of the `scxml` component: SCXML terms and the pure lifecycle
   machine evaluator (machines from propositions, structural checks, transition,
   retract, undo and change checking). The implementation lives in
   `kimun.scxml.machine`; callers require only this namespace."
  (:require [kimun.scxml.machine :as impl]))

(def scxml-iri
  "The namespace of the SCXML terms, `vocab.scxml` (W3C SCXML 1.0, 2015-09-01)."
  impl/scxml-iri)

(def retract-event
  "The event a retraction of the subject raises: its transition is `on_delete`."
  impl/retract-event)

(def datamodels
  "The values of `scxml/datamodel` the evaluator understands (none means Datalog)."
  impl/datamodels)

(def target-class-relation
  "The relation that binds a machine to the class of the nodes it governs
   (SHACL `sh:targetClass`)."
  impl/target-class-relation)

(def path-relation
  "The relation that names the node property holding the state (SHACL `sh:path`)."
  impl/path-relation)

(defn standing
  "The propositions of `db` that no proposition `:replaces`, in document order."
  [db]
  (impl/standing db))

(defn machine-ids
  "The sorted names of the terms of `db` typed `vocab.scxml/scxml`."
  [db]
  (impl/machine-ids db))

(defn machine
  "The state machine `id` of `db` as data, or nil when `id` is not a machine."
  [db id]
  (impl/machine db id))

(defn machines
  "Every state machine of `db`, sorted by id."
  [db]
  (impl/machines db))

(defn check-machine
  "The structural findings of machine `m` (a `machine` map)."
  [m]
  (impl/check-machine m))

(defn check-machines
  "`check-machine` over every machine of `db`, plus shared state/binding findings."
  [db]
  (impl/check-machines db))

(defn targets?
  "Whether the node named `node` is governed by machine `m` of `db`."
  [db m node]
  (impl/targets? db m node))

(defn current-state
  "The state of `node` in machine `m` of `db`, as `kimun.scxml.machine/current-state`."
  [db m node]
  (impl/current-state db m node))

(defn transition
  "Evaluates, without writing, `event` on `subject` in `machine` of `db`."
  [db machine subject event]
  (impl/transition db machine subject event))

(defn on-retract
  "`transition` on `retract-event`: what the retraction of `subject` closes it with."
  [db machine subject]
  (impl/on-retract db machine subject))

(defn undo
  "How to undo the last state change of `subject` in `machine` without deleting history."
  [db machine subject]
  (impl/undo db machine subject))

(defn check-change
  "Whether proposition `new` of `db` is a valid change of state, as
   `kimun.scxml.machine/check-change`."
  [db new]
  (impl/check-change db new))

(defn check-changes
  "Every invalid change of state in `db`."
  [db]
  (impl/check-changes db))
