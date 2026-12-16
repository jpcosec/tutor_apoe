(ns kimun.base.ref
  "Canonical references between views (docs/v2/drafts/diseno-vistas-y-grafo.md
   §3.1): one string names a thing of kimun's world. Pure Ring 0, no I/O:
   `parse` a string into `{:kind …}`, `render` it back, and `label` it.

   | prefix          | kind           | fields              |
   |-----------------|----------------|---------------------|
   | (none), `term:` | `:term`        | `:name`             |
   | `at:`           | `:anchor`      | `:path` `:locator`  |
   | `doc:`          | `:doc`         | `:path`             |
   | `files:`        | `:files`       | `:pattern`          |
   | `generated:`    | `:generated`   | `:path`             |
   | `prop:`         | `:proposition` | `:id`               |
   | `rel:`          | `:relation`    | `:name`             |
   | `view:`         | `:view`        | `:name`             |

   An anchor renders as `at:<path>` when its locator is empty and as
   `at:<path>#<pr-str of the locator vector>` otherwise, the same IDs
   `node-id` (formerly of the graph adapter) has always produced. A term renders
   without prefix, unless its bare name would parse as another kind."
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [kimun.base.err :as err]))

(def prefixes
  "Prefix string of every kind that carries one (a term needs none)."
  {:term "term:"
   :anchor "at:"
   :doc "doc:"
   :files "files:"
   :generated "generated:"
   :proposition "prop:"
   :relation "rel:"
   :view "view:"})

(def ^:private field-of
  "The single string field of every kind but `:anchor`."
  {:term :name :doc :path :files :pattern :generated :path
   :proposition :id :relation :name :view :name})

(def ^:private ns-term-re
  "Matches a namespaced term `ns:nombre` whose namespace obeys `^[a-z][a-z0-9-]*$`."
  #"^([a-z][a-z0-9-]*):(.+)$")

(defn- invalid
  "Raises `:ref/invalid` with message `msg` for input `x`."
  [msg x]
  (err/raise :ref/invalid msg {:ref x}))

(defn- non-blank
  "`s` when it is a non-blank string, else raises `:ref/invalid` for `whole`."
  [s whole what]
  (if (and (string? s) (not (str/blank? s)))
    s
    (invalid (str "reference " (pr-str whole) " has an empty " what) whole)))

(defn- parse-locator
  "Reads the EDN `text` of an anchor locator; must be a vector."
  [text whole]
  (let [v (err/rescue-any (fn [_] ::bad) (edn/read-string text))]
    (if (vector? v)
      v
      (invalid (str "reference " (pr-str whole) " has a locator that is not an EDN vector") whole))))

(defn- parse-anchor
  "`{:kind :anchor :path :locator}` from the text after `at:`. The locator
   starts at the first `#[`."
  [body whole]
  (let [i (str/index-of body "#[")]
    (if (nil? i)
      {:kind :anchor :path (non-blank body whole "path") :locator []}
      {:kind :anchor
       :path (non-blank (subs body 0 i) whole "path")
       :locator (parse-locator (subs body (inc i)) whole)})))

(defn- prefixed
  "`[kind body]` when `s` starts with one of `prefixes`, else nil."
  [s]
  (some (fn [[k p]] (when (str/starts-with? s p) [k (subs s (count p))]))
        prefixes))

(defn parse
  "Parses the reference string `s` into `{:kind k …}` (see the namespace
   table). A string `<ns>:<name>` with `<ns>` matching `^[a-z][a-z0-9-]*$` not
   in `prefixes` parses as `{:kind :term :ns ns :name name}`; any other string
   without a known prefix is a bare term `{:kind :term :name s}`. Raises
   `:ref/invalid` on a blank string, an empty name or path, or a locator that
   is not an EDN vector."
  [s]
  (when-not (string? s)
    (invalid (str "a reference is a string, got " (pr-str s)) s))
  (non-blank s s "name")
  (if-let [[k body] (prefixed s)]
    (if (= :anchor k)
      (parse-anchor body s)
      {:kind k (field-of k) (non-blank body s (name (field-of k)))})
    (if-let [[_ ns-str nm-str] (re-matches ns-term-re s)]
      {:kind :term :ns ns-str :name (non-blank nm-str s "name")}
      {:kind :term :name s})))

(defn render
  "Renders the reference map `m` (as `parse` returns it) to its canonical
   string; `(render (parse s))` is `s` for a canonical `s`. Raises
   `:ref/invalid` on an unknown kind or a missing field."
  [m]
  (let [k (:kind m)]
    (case k
      :anchor (let [p (non-blank (:path m) m "path")
                    loc (:locator m)]
                (if (seq loc)
                  (str "at:" p "#" (pr-str (vec loc)))
                  (str "at:" p)))
      :term (let [n (non-blank (:name m) m "name")
                  ns-str (:ns m)]
              (if (some? ns-str)
                (str (non-blank ns-str m "namespace") ":" n)
                (if (or (prefixed n) (re-matches ns-term-re n))
                  (str "term:" n)
                  n)))
      (if-let [f (field-of k)]
        (str (prefixes k) (non-blank (get m f) m (name f)))
        (invalid (str "unknown reference kind " (pr-str k)) m)))))

(defn label
  "A short human label for the reference map `m`: the name, path or pattern;
   an anchor adds its locator; a proposition shows the first 10 characters of
   its id."
  [m]
  (case (:kind m)
    :anchor (if (seq (:locator m))
              (str (:path m) " " (pr-str (vec (:locator m))))
              (:path m))
    :proposition (let [id (str (:id m))] (subs id 0 (min 10 (count id))))
    :term (if-let [ns-str (:ns m)]
            (str ns-str ":" (:name m))
            (str (:name m)))
    (str (get m (field-of (:kind m))))))

(defn endpoint-ref
  "The canonical reference string (`render`) of the normalized proposition
   endpoint `node`, nil for a literal. It is the only implementation:
   `node-id` and `kimun.kernel.anchoring.declared` use it,
   so a view never rebuilds it from JSON."
  [node]
  (when (map? node)
    (some-> (cond
              (contains? node :term) {:kind :term :name (:term node)}
              (contains? node :anchor) {:kind :anchor :path (get-in node [:anchor :path])
                                        :locator (vec (get-in node [:anchor :locator]))}
              (contains? node :files) {:kind :files :pattern (:files node)}
              (contains? node :generated) {:kind :generated :path (get-in node [:generated :path])}
              (contains? node :proposition) {:kind :proposition :id (:proposition node)}
              :else nil)
            render)))

(defn node-id
  "Maps a normalized proposition endpoint node to a stable graph node ID: its
   canonical reference string (`endpoint-ref`), `col:<ids>` for a collection
   vector, or `lit:<edn>` for a literal. A typed literal is
   `lit:\"<form>\"^^<datatype>` and a text with a language `lit:\"<text>\"@<tag>`
   (the RDF way of writing them), so the id does not depend on map key order."
  [node]
  (or (endpoint-ref node)
      (when (vector? node)
        (str "col:" (pr-str (mapv node-id node))))
      (when (and (map? node) (contains? node :literal))
        (str "lit:" (pr-str (:literal node))
             (if (contains? node :lang)
               (str "@" (:lang node))
               (str "^^" (:datatype node)))))
      (str "lit:" (pr-str node))))
