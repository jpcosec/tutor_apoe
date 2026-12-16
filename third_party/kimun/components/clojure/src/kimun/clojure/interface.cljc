(ns kimun.clojure.interface
  "Public interface of the `clojure` component: structural anchors of Clojure
   source (`.clj`/`.cljc`) as evidence. The implementation lives in
   `kimun.clojure.anchors`; callers require only this namespace."
  (:require [kimun.clojure.anchors :as impl]))

(defn element-selector
  "Parses a Clojure element selector (`{:defn s}`, `{:def s}`, `{:ns s}`,
   `{:docstring s}` or `{:ns-docstring s}`) or returns nil."
  [locator]
  (impl/element-selector locator))

(defn selector
  "The definition name of `locator` when it is a `{:defn \"name\"}` selector, else nil."
  [locator]
  (impl/selector locator))

(defn elements
  "The top-level elements of Clojure `text` (see `kimun.clojure.anchors/elements`)."
  ([host text] (impl/elements host text))
  ([host text cst] (impl/elements host text cst)))

(defn matching-elements
  "The elements of `elems` selected by `selector-map`."
  [elems selector-map]
  (impl/matching-elements elems selector-map))

(defn code-outline
  "The namespace and top-level definition outline of Clojure `text`."
  ([text] (impl/code-outline text))
  ([text cst] (impl/code-outline text cst)))

(defn definitions
  "The Clojure definitions of `text` as anchor rows (see `kimun.clojure.anchors/definitions`)."
  ([host text] (impl/definitions host text))
  ([host text cst] (impl/definitions host text cst)))

(defn matching
  "The definitions of `defs` selected by `selector-map`."
  [defs selector-map]
  (impl/matching defs selector-map))

(defn resolve
  "Resolves `selector-map` against `defs` as `:{status :unresolved|:resolved|:ambiguous}`."
  [defs selector-map]
  (impl/resolve defs selector-map))

(defn read-locator
  "The inner locator of `(at path & locator)` when it is a Clojure selector."
  [at path locator]
  (impl/read-locator at path locator))

(def language
  "Clojure (`.clj`, `.cljc`) as a `kimun.kernel.trees.language` map."
  impl/language)
