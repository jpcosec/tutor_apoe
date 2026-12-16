(ns kimun.languages.interface.languages
  "Public interface of the `languages` component sub-namespace `languages`: delegating wrappers over `kimun.languages.languages` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.languages.languages :as impl]))

(def default "Delegates to `kimun.languages.languages/default`; see the component interface." impl/default)
