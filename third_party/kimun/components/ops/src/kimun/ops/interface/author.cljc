(ns kimun.ops.interface.author
  "Public interface of the `ops` component sub-namespace `author`: delegating wrappers over `kimun.ops.author` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ops.author :as impl]))

(defn now-iso "Delegates to `kimun.ops.author/now-iso`; see the component interface." [& args] (apply impl/now-iso args))

(defn resolve-author "Delegates to `kimun.ops.author/resolve-author`; see the component interface." [& args] (apply impl/resolve-author args))
