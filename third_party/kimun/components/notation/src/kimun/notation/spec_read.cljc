(ns kimun.notation.spec-read
  "Reading back a specIR spec YAML (the way back of
   `kimun.notation.spec-export`, docs/v2/principios.md principle 2): what
   nodes and which `[from relation to]` pairs the spec says, by the spec ids.
   Four spec types are read, the four kimun exports:

   - `state`: the `id` of each of `states`; each transition is `[from on
     to]` and each `contains` of a state is `[state \"contains\" child]`;
   - `component`: the keys of `nodes`; each edge is `[from relation to]` and
     each `contains` of a node is `[node \"contains\" child]`;
   - `class`: the keys of `classes`; each relation is `[from label to]`, or
     `[from relation to]` when it has no label (the export writes the label
     only when the kimun relation is not the UML kind);
   - `activity`: the keys of `steps`; a `next` is `[step \"next\" target]`
     and each entry of `branches` is `[step key target]`.

   Raises `:export/unreadable` when the text is not YAML or not a map, and
   `:export/unsupported` on another type."
  (:require [clj-yaml.core :as yaml]
            [kimun.base.interface.err :as err]))

(defn- contains-pairs
  "`[parent \"contains\" child]` for every child of the `contains` list of
   each `[id entry]` of `entries`."
  [entries]
  (for [[id e] entries
        child (get e "contains")]
    [(str id) "contains" (str child)]))

(defn- read-state [data]
  (let [states (get data "states")]
    {:nodes (set (map #(str (get % "id")) states))
     :edges (set (concat (for [t (get data "transitions")]
                           [(str (get t "from")) (str (get t "on")) (str (get t "to"))])
                         (contains-pairs (map (juxt #(get % "id") identity) states))))}))

(defn- read-component [data]
  (let [nodes (get data "nodes")]
    {:nodes (set (map str (keys nodes)))
     :edges (set (concat (for [e (get data "edges")]
                           [(str (get e "from")) (str (get e "relation")) (str (get e "to"))])
                         (contains-pairs nodes)))}))

(defn- read-class [data]
  {:nodes (set (map str (keys (get data "classes"))))
   :edges (set (for [r (get data "relations")]
                 [(str (get r "from")) (str (or (get r "label") (get r "relation"))) (str (get r "to"))]))})

(defn- read-activity [data]
  (let [steps (get data "steps")]
    {:nodes (set (map str (keys steps)))
     :edges (set (concat (for [[id s] steps :when (get s "next")]
                           [(str id) "next" (str (get s "next"))])
                         (for [[id s] steps
                               [k target] (get s "branches")]
                           [(str id) (str k) (str target)])))}))

(defn read-spec
  "`{:id :type :nodes #{spec-id} :edges #{[from relation to]}}` of specIR
   spec YAML `text` (see the namespace docstring)."
  [text]
  (let [m (err/rescue-any (fn [e] (err/raise :export/unreadable (str "the spec is not YAML: " (ex-message e)) {}))
                          (yaml/parse-string (str text) :keywords false))
        _ (when-not (map? m) (err/raise :export/unreadable "the spec is not a YAML map" {}))
        type (str (get m "type"))
        data (get m "data")
        read (case type
               "state" read-state
               "component" read-component
               "class" read-class
               "activity" read-activity
               (err/raise :export/unsupported (str "cannot read back a spec of type `" type "`") {:type type}))]
    (assoc (read data) :id (get m "id") :type type)))
