(ns kimun.markdown.interface.cst-ast
  "Public interface of the `markdown` component sub-namespace `cst-ast`: delegating wrappers over `kimun.markdown.cst-ast` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.markdown.cst-ast :as impl]))

(defn segment "Delegates to `kimun.markdown.cst-ast/segment`; see the component interface." [& args] (apply impl/segment args))

(defn text "Delegates to `kimun.markdown.cst-ast/text`; see the component interface." [& args] (apply impl/text args))
