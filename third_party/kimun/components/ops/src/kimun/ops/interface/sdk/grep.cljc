(ns kimun.ops.interface.sdk.grep
  "Public interface of the `ops` component sub-namespace `sdk.grep`: delegating wrappers over `kimun.ops.sdk.grep` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ops.sdk.grep :as impl]))

(defn grep-project "Delegates to `kimun.ops.sdk.grep/grep-project`; see the component interface." [& args] (apply impl/grep-project args))

(defn project-root-for "Delegates to `kimun.ops.sdk.grep/project-root-for`; see the component interface." [& args] (apply impl/project-root-for args))

(defn search-docs "Delegates to `kimun.ops.sdk.grep/search-docs`; see the component interface." [& args] (apply impl/search-docs args))
