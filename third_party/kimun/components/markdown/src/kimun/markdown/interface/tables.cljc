(ns kimun.markdown.interface.tables
  "Public interface of the `markdown` component sub-namespace `tables`: delegating wrappers over `kimun.markdown.tables` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.markdown.tables :as impl]))

(def language "Delegates to `kimun.markdown.tables/language`; see the component interface." impl/language)

(defn read-table "Delegates to `kimun.markdown.tables/read-table`; see the component interface." [& args] (apply impl/read-table args))
