(ns kimun.yaml.interface
  "Public interface of the `yaml` component: structural anchors of YAML
   (`.yaml`, `.yml` and the YAML of Markdown frontmatter) as evidence. The
   implementation lives in `kimun.yaml.anchors`; callers require only this
   namespace."
  (:require [kimun.yaml.anchors :as impl]))

(defn parts
  "The parts of the YAML `text` (see `kimun.yaml.anchors/parts`), in source
   order: `[{:locator {:key [K …]} :kind :key :lines :text :hash}]`. `cst`
   defaults to the pod's `parse-lang` of `text` with grammar `yaml`."
  ([host text] (impl/parts host text))
  ([host text cst] (impl/parts host text cst)))

(defn read-locator
  "The inner `locator` of `(at path & locator)` declared at `at` as `{:kind :key
   :locator {:key [K …]}}` when it is a YAML key path; nil when its first
   element is a vector; raises `declare/bad-locator` for any other form."
  [at path locator]
  (impl/read-locator at path locator))

(def language
  "YAML (`.yaml`, `.yml`) as a `kimun.kernel.trees.language` map; see
   `kimun.yaml.anchors/language`."
  impl/language)
