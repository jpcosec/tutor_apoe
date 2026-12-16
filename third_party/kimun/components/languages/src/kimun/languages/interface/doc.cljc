(ns kimun.languages.interface.doc
  "Public interface of the `languages` component sub-namespace `doc`: delegating wrappers over `kimun.languages.doc` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.languages.doc :as impl]))

(defn doc-of "Delegates to `kimun.languages.doc/doc-of`; see the component interface." [& args] (apply impl/doc-of args))
