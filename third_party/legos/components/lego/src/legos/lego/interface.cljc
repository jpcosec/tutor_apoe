(ns legos.lego.interface
  "Public interface of the `lego` component: the one definition of a lego,
   enforced (SHACL shapes of `legos.onto` plus file rules), and the graph
   projection of the declared Pieces."
  (:require [legos.lego.core :as core]))

(def rules
  "Non-SHACL rules, id -> text (the SHACL ones live in `legos.onto`)."
  core/rules)

(defn pieces-of
  "Pieces declared in a Kimun db, as maps `{:id :capability :ports :inputs :outputs :effects :implements :component :completion-tests :self}`."
  [db]
  (core/pieces-of db))

(defn validate-graph
  "Validates every declared Piece of `world`: `{:ok :findings [{:rule :focus :message}] :pieces :other}`. Raises when the semantic engine is not installed (`bb semantic-env`)."
  [world]
  (core/validate-graph world))

(defn static-findings
  "Findings of every rule that needs no semantic engine, over the live graph of `world`."
  [world]
  (core/static-findings world))

(defn describe
  "A Piece of `pieces-of` plus `:purpose`, `:responsibilities` and `:does-not` from its Self document, as Kimun projected it into `db`."
  [db root piece]
  (core/describe db root piece))

(defn close-engine!
  "Stops the Python semantic process started by `validate-graph`."
  []
  (core/close-engine!))

(def compositions-dir
  "Where the folders of composed legos live, relative to the project root."
  core/compositions-dir)

(defn lego-dir
  "The folder of `piece` (a map of `pieces-of`) under `root`: `components/<c>/lego` or `legos/compositions/<n>`."
  [root piece]
  (core/lego-dir root piece))

(defn composition-steps
  "The Process (`steps.edn`: `{:steps :result}`) of the composed lego `name` under `root`, or nil."
  [root name]
  (core/composition-steps root name))

(defn types-of
  "`{name structure}` of every DataType declared in `db` (see `legos.lego.core/resolve-type`)."
  [db]
  (core/types-of db))
