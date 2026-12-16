(ns kimun.markdown.ast
  "Markdown text → neutral structural AST of the SLDB-MD profile (docs/v2/04
   §3.2, §4, §7). Markdown is read only with the tree-sitter pod
   (`kimun.lib.markdown.cst-ast`, decision 13 of 2026-12-01): there is no
   in-process parser to fall back to, and reading without the pod raises
   `:markdown/parser-unavailable`. Total: anything outside the profile
   becomes an :opaque block."
  (:require [kimun.markdown.cst-ast :as cst-ast]))

(defn parse
  "Markdown text → neutral AST `{:type :document :attrs {} :children [...]}`
   by the pod view (`kimun.lib.markdown.cst-ast/parse`)."
  [host s]
  (cst-ast/parse host s))
