(ns kimun.languages.languages
  "The default registry of languages: the `kimun.kernel.trees.language` maps the
   kernel anchors, checks and re-anchors with when nobody says otherwise. The kernel
   never requires a language; whoever calls `kimun.kernel.anchoring.declared` passes
   `:languages default` (or a registry of its own). Markdown is the reader of an
   inner locator on a path no language accepts, or one the accepting language does
   not place: it carries `:reads-unaccepted true`, and the order of the registry
   does not change any answer. The code languages (Python, JavaScript, TypeScript,
   TSX, SQL) are the maps of the one generic tree-sitter adapter
   `kimun.lib.code.anchors`, one per table of `kimun.lib.code.grammars`. YAML
   (`kimun.yaml.interface`) reads `.yaml`/`.yml` files and the YAML of a
   frontmatter; `:table` (`kimun.lib.markdown.tables`) accepts no path and is
   reached only through `{:in :table}` after a table block."
  (:require [kimun.markdown.interface.anchors :as markdown]
            [kimun.clojure.interface :as clojure]
            [kimun.code.interface.anchors :as code]
            [kimun.markdown.interface.tables :as tables]
            [kimun.yaml.interface :as yaml]))

(def default
  "Markdown (`:reads-unaccepted`), Clojure, the code languages of
   `kimun.lib.code.anchors/languages`, YAML and the Markdown table."
  (-> [(assoc markdown/language :reads-unaccepted true) clojure/language]
      (into code/languages)
      (conj yaml/language tables/language)))
