(ns kimun.markdown.interface.ast
  "Public interface of the `markdown` component sub-namespace `ast`: delegating wrappers over `kimun.markdown.ast` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.markdown.ast :as impl]))

(defn parse "Delegates to `kimun.markdown.ast/parse`; see the component interface." [& args] (apply impl/parse args))
