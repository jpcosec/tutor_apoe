(ns kimun.markdown.interface.lines
  "Public interface of the `markdown` component sub-namespace `lines`: delegating wrappers over `kimun.markdown.lines` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.markdown.lines :as impl]))

(defn block-text "Delegates to `kimun.markdown.lines/block-text`; see the component interface." [& args] (apply impl/block-text args))

(defn strip-cr "Delegates to `kimun.markdown.lines/strip-cr`; see the component interface." [& args] (apply impl/strip-cr args))
