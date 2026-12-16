(ns kimun.ops.interface.stores
  "Public interface of the `ops` component sub-namespace `stores`: delegating wrappers over `kimun.ops.stores` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ops.stores :as impl]))

(defn changed-data "Delegates to `kimun.ops.stores/changed-data`; see the component interface." [& args] (apply impl/changed-data args))

(defn eval-ro "Delegates to `kimun.ops.stores/eval-ro`; see the component interface." [& args] (apply impl/eval-ro args))

(defn pointer "Delegates to `kimun.ops.stores/pointer`; see the component interface." [& args] (apply impl/pointer args))

(defn safe-git-changed "Delegates to `kimun.ops.stores/safe-git-changed`; see the component interface." [& args] (apply impl/safe-git-changed args))

(defn seen-dir "Delegates to `kimun.ops.stores/seen-dir`; see the component interface." [& args] (apply impl/seen-dir args))

(defn set-pointer! "Delegates to `kimun.ops.stores/set-pointer!`; see the component interface." [& args] (apply impl/set-pointer! args))

(defn write-project-file! "Delegates to `kimun.ops.stores/write-project-file!`; see the component interface." [& args] (apply impl/write-project-file! args))
