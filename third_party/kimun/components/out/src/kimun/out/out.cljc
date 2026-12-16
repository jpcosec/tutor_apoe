(ns kimun.out.out
  "Result envelopes of the `kimun` CLI and their rendering (docs/v2/06 §1):
   envelope constructors live in `kimun.ops.envelope` (re-exported here),
   and `emit` renders one envelope value as json, edn, text, md, yaml or ast
   (the `:markdown` projection of the data when the command provides one, else
   the text form). Building or rendering an envelope never performs I/O;
   printing is the caller's job."
  (:require [cheshire.core :as json]
            [clj-yaml.core :as yaml]
            [clojure.string :as str]
            [kimun.ops.interface.envelope :as env]))

(defn type-name
  "The wire form of an error type (`kimun.ops.envelope/type-name`): a
   keyword `:store/error` becomes the string \"store/error\"; strings pass
   through."
  [t]
  (env/type-name t))

(defn ok
  "A success envelope (`kimun.ops.envelope/ok`) for `command` (a string
   such as \"stores check\"). `extra` may carry `:store {:name :path}`,
   `:revision` (head or nil), `:data` and `:warnings` (default [])."
  [command extra]
  (env/ok command extra))

(defn failure
  "A failure envelope (`kimun.ops.envelope/failure`): `type` (keyword or
   string), a human `message`, the reproducing `data` (never a stacktrace) and
   the process `exit` code."
  [type message data exit]
  (env/failure type message data exit))

(defn exit-code
  "Process exit code of an envelope (`kimun.ops.envelope/exit-code`): 0 for
   success, its `:exit` otherwise."
  [envelope]
  (env/exit-code envelope))

(defn- value-str [v]
  (cond (string? v) v
        (keyword? v) (type-name v)
        (nil? v) "nil"
        :else (pr-str v)))

(defn- kv-line [indent k v]
  (let [v' (value-str v)]
    (if (and (string? v) (str/includes? v "\n"))
      (str indent (value-str k) ":\n" v')
      (str indent (value-str k) ": " v'))))

(defn- sorted-entries [m]
  (sort-by (comp str key) m))

(defn- text-success [{:keys [command data revision]}]
  (let [body (cond (= "help" command) [(:usage data)]
                   (map? data) (map (fn [[k v]] (kv-line "" k v)) (sorted-entries data))
                   (sequential? data) (map value-str data)
                   (nil? data) []
                   :else [(value-str data)])
        rev (when (and revision (not (string? data))) [(str "revision: " revision)])]
    (str/join "\n" (concat body rev))))

(defn- text-failure [{:keys [error]}]
  (let [{:keys [type message data]} error]
    (str/join "\n" (cons (str "✗ " type ": " message)
                         (map (fn [[k v]] (kv-line "  " k v)) (sorted-entries data))))))

(defn emit
  "Renders `envelope` as a string in format `fmt`: \"json\" (pretty, via
   cheshire), \"edn\" (`pr-str`, reads back with clojure.edn) or \"text\"
   (human: `key: value` lines of :data when it is a map, one line per item when
   it is sequential, the string itself when :data is a string — a document,
   printed raw so it can be piped — then `revision: …` when present and the
   data is not a string; failures render as
   `✗ <type>: <message>` followed by indented `key: value` lines of the data)."
  [envelope fmt]
  (case fmt
    "json" (json/generate-string envelope {:pretty true})
    "edn" (pr-str envelope)
    "text" (if (:ok envelope) (text-success envelope) (text-failure envelope))
    "ast" (pr-str (or (get-in envelope [:data :ast]) envelope))
    "yaml" (yaml/generate-string (json/parse-string (json/generate-string envelope))
                                 :dumper-options {:flow-style :block})
    "md" (cond (not (:ok envelope)) (text-failure envelope)
               (string? (get-in envelope [:data :markdown])) (get-in envelope [:data :markdown])
               :else (text-success envelope))
    (json/generate-string envelope {:pretty true})))
