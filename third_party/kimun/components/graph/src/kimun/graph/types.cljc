(ns kimun.graph.types
  "Pure node kind recognition and governed schema validation for the Ring 0
   kernel database."
  (:require [clojure.string :as str]
            [kimun.base.interface.err :as err]))

(def node-kinds
  "Set of recognized node kind keywords in propositions and type bindings."
  #{:term :anchor :files :generated :proposition :literal :collection})

(def relation-kinds
  "Set of recognized relation kind keywords (`:object`, `:datatype`, `:annotation`, `:property`)."
  #{:object :datatype :annotation :property})

(defn node-kind
  "Returns the keyword kind of `node`: `:term`, `:anchor`, `:files`,
   `:generated`, `:proposition`, `:literal`, `:collection`, or `:unknown`. A
   literal is an untyped scalar (string, number, keyword, boolean) or a map with
   `:literal` (`kimun.kernel.graph.literal`). A collection is a vector whose
   elements are recognized non-unknown nodes."
  [node]
  (cond
    (map? node)
    (cond
      (contains? node :term)        :term
      (contains? node :anchor)      :anchor
      (contains? node :files)       :files
      (contains? node :generated)   :generated
      (contains? node :proposition) :proposition
      (contains? node :literal)     :literal
      :else                         :unknown)

    (vector? node)
    (if (every? #(not= :unknown (node-kind %)) node)
      :collection
      :unknown)

    (or (string? node) (number? node) (keyword? node) (boolean? node))
    :literal

    :else
    :unknown))

(defn- ok
  "Returns a passing validation result."
  []
  {:ok? true :error nil})

(defn- bad
  "Returns a failing validation result with message `msg`."
  [msg]
  {:ok? false :error msg})

(defn- non-blank-str?
  "True when `x` is a non-blank string."
  [x]
  (and (string? x) (not (str/blank? x))))

(defn- coll-of?
  "True when `x` is sequential or a set and every element satisfies `pred`."
  [pred x]
  (and (or (sequential? x) (set? x))
       (every? pred x)))

(defn- valid-regex-str?
  "True when `s` is a string that compiles as a regular expression."
  [s]
  (and (string? s)
       (err/rescue-any (constantly false) (re-pattern s) true)))

(defn- first-error
  "Evaluates `checks`, each `[predicate error-message]`, returning `(bad msg)` for
   the first failing check or `(ok)`."
  [checks]
  (or (some (fn [[pass? msg]] (when-not pass? (bad msg))) checks)
      (ok)))

(defn valid-type-def?
  "Validates a `(def-type name spec)` specification map, returning
   `{:ok? bool :error string-or-nil}`."
  [spec]
  (if-not (map? spec)
    (bad "type spec must be a map")
    (let [kind (:kind spec)
          has-kind? (contains? spec :kind)
          has-doc? (contains? spec :doc)
          has-desc? (contains? spec :description)
          has-req? (contains? spec :required-keys)
          has-sec? (contains? spec :sections)
          has-pat? (contains? spec :pattern)
          has-min? (contains? spec :min-length)
          has-max? (contains? spec :max-length)
          has-nb? (contains? spec :non-blank?)
          has-inc? (contains? spec :must-include)
          min-len (:min-length spec)
          max-len (:max-length spec)]
      (first-error
       [[(or (not has-kind?)
             (keyword? kind)
             (and (coll-of? keyword? kind) (boolean (seq kind))))
         ":kind must be a keyword or non-empty collection of keywords"]
        [(or (not has-doc?) (non-blank-str? (:doc spec)))
         ":doc must be a non-blank string"]
        [(or (not has-desc?) (non-blank-str? (:description spec)))
         ":description must be a non-blank string"]
        [(or (not has-req?) (coll-of? #(or (string? %) (keyword? %)) (:required-keys spec)))
         ":required-keys must be a collection of strings or keywords"]
        [(or (not has-sec?) (coll-of? non-blank-str? (:sections spec)))
         ":sections must be a collection of non-blank strings"]
        [(or (not has-pat?) (valid-regex-str? (:pattern spec)))
         ":pattern must be a valid regex pattern string"]
        [(or (not has-min?) (and (integer? min-len) (>= min-len 0)))
         ":min-length must be a non-negative integer"]
        [(or (not has-max?) (and (integer? max-len) (>= max-len 0)))
         ":max-length must be a non-negative integer"]
        [(or (not (and has-min? has-max? (integer? min-len) (integer? max-len)))
             (<= min-len max-len))
         ":min-length cannot exceed :max-length"]
        [(or (not has-nb?) (boolean? (:non-blank? spec)))
         ":non-blank? must be a boolean"]
        [(or (not has-inc?)
             (non-blank-str? (:must-include spec))
             (coll-of? non-blank-str? (:must-include spec)))
         ":must-include must be a non-blank string or collection of non-blank strings"]]))))

(defn valid-plugin-def?
  "Validates a `(def-plugin name spec)` specification map, returning
   `{:ok? bool :error string-or-nil}`."
  [spec]
  (if-not (map? spec)
    (bad "plugin spec must be a map")
    (first-error
     [[(or (not (contains? spec :doc)) (non-blank-str? (:doc spec)))
       ":doc must be a non-blank string"]
      [(or (not (contains? spec :description)) (non-blank-str? (:description spec)))
       ":description must be a non-blank string"]
      [(or (not (contains? spec :version)) (non-blank-str? (:version spec)))
       ":version must be a non-blank string"]
      [(or (not (contains? spec :commands))
           (map? (:commands spec))
           (sequential? (:commands spec))
           (set? (:commands spec)))
       ":commands must be a map or collection"]
      [(or (not (contains? spec :options)) (map? (:options spec)))
       ":options must be a map"]
      [(or (not (contains? spec :spec)) (map? (:spec spec)))
       ":spec must be a map"]])))

(defn valid-command-def?
  "Validates a `(def-command plugin name spec)` specification map, returning
   `{:ok? bool :error string-or-nil}`."
  [spec]
  (if-not (map? spec)
    (bad "command spec must be a map")
    (first-error
     [[(or (not (contains? spec :doc)) (non-blank-str? (:doc spec)))
       ":doc must be a non-blank string"]
      [(or (not (contains? spec :description)) (non-blank-str? (:description spec)))
       ":description must be a non-blank string"]
      [(or (not (contains? spec :options)) (map? (:options spec)))
       ":options must be a map"]
      [(or (not (contains? spec :spec)) (map? (:spec spec)))
       ":spec must be a map"]
      [(or (not (contains? spec :args)) (sequential? (:args spec)) (map? (:args spec)))
       ":args must be a sequence or map"]
      [(or (not (contains? spec :handler)) (nil? (:handler spec)) (fn? (:handler spec)))
       ":handler must be a function"]
      [(or (not (contains? spec :read-only)) (boolean? (:read-only spec)))
       ":read-only must be a boolean"]
      [(or (not (contains? spec :read-only?)) (boolean? (:read-only? spec)))
       ":read-only? must be a boolean"]])))
