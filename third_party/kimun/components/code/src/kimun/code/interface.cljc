(ns kimun.code.interface
  "Public interface of the `code` component: the generic tree-sitter adapter
   over grammar tables (Python, JavaScript, TypeScript, TSX, SQL), code anchors
   and Python CLI command reading. The implementation lives in
   `kimun.code.{anchors,grammars,cli}`; callers require only this namespace."
  (:require [kimun.code.anchors :as anchors]
            [kimun.code.grammars :as grammars]
            [kimun.code.cli :as cli]))

(def python "Python grammar table." grammars/python)
(def javascript "JavaScript grammar table." grammars/javascript)
(def typescript "TypeScript grammar table." grammars/typescript)
(def tsx "TSX grammar table." grammars/tsx)
(def sql "SQL grammar table." grammars/sql)
(def all "Every grammar table, in registry order." grammars/all)
(def selector-keys "The keys of the uniform code selector." anchors/selector-keys)
(def languages "The language maps of every grammar, in order." anchors/languages)

(defn node-text
  "The text slice `bytes` of CST `node`."
  [bytes node]
  (anchors/node-text bytes node))

(defn span-lines
  "The half-open `[start end)` 0-based line range of CST `node`."
  [node]
  (anchors/span-lines node))

(defn cleandoc
  "`s` with the indentation of a docstring removed, like Python's `inspect.cleandoc`."
  [s]
  (anchors/cleandoc s))

(defn named-children
  "The named children of CST `node`."
  [node]
  (anchors/named-children node))

(defn field-child
  "The child of `node` at field `f`, or nil."
  [node f]
  (anchors/field-child node f))

(defn field-children
  "The children of `node` at field `f`."
  [node f]
  (anchors/field-children node f))

(defn string-value
  "The value of string-literal CST `node`."
  [bytes node]
  (anchors/string-value bytes node))

(defn unwrap
  "`{:outer :node :spec :wrappers}` when CST `node` is a definition, or nil."
  [table node]
  (anchors/unwrap table node))

(defn parse
  "The CST of `text` under the grammar of `table`."
  [table text]
  (anchors/parse table text))

(defn symbols
  "The symbols of `text` under `table`, in source order."
  ([table text] (anchors/symbols table text))
  ([table text cst] (anchors/symbols table text cst)))

(defn imports
  "The module names the top-level imports of `text` name, in source order, distinct."
  ([table text] (anchors/imports table text))
  ([table text cst] (anchors/imports table text cst)))

(defn module-docstring
  "The docstring of the file (`:first-string` grammars only), or nil."
  ([table text] (anchors/module-docstring table text))
  ([table text cst] (anchors/module-docstring table text cst)))

(defn elements
  "The anchorable parts of `text` under `table`."
  ([host table text] (anchors/elements host table text))
  ([host table text cst] (anchors/elements host table text cst)))

(defn code-outline
  "What a reader sees of a code file: language, docstring, imports and symbols."
  ([table text] (anchors/code-outline table text))
  ([table text cst] (anchors/code-outline table text cst)))

(defn top-level-blocks
  "The top-level nodes of `text` as `{:kind :lines :hash :bytes}`."
  [host table text]
  (anchors/top-level-blocks host table text))

(defn extension
  "The lower-case extension of `path`, or nil."
  [path]
  (anchors/extension path))

(defn table-for
  "The grammar table whose extensions include `path`'s extension, or nil."
  ([path] (anchors/table-for path))
  ([tables path] (anchors/table-for tables path)))

(defn selector
  "`{:key k :path p}` for a valid uniform code selector, else nil."
  [locator]
  (anchors/selector locator))

(defn matching-elements
  "The parts of `parts` whose `:locator` is `locator`, in source order."
  [parts locator]
  (anchors/matching-elements parts locator))

(defn read-locator
  "The inner locator of `(at path & locator)` when it is a uniform code selector."
  [at path locator]
  (anchors/read-locator at path locator))

(defn language
  "The `kimun.trees.interface.language` map of grammar `table`."
  [table]
  (anchors/language table))

(defn commands
  "The commands of Python `text` (argparse/click/typer), in source order."
  ([text] (cli/commands text))
  ([text cst] (cli/commands text cst)))
