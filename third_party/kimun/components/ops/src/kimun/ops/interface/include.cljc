(ns kimun.ops.interface.include
  "Public interface of the `ops` component sub-namespace `include`: delegating wrappers over `kimun.ops.include` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ops.include :as impl]))

(defn config-plan "Delegates to `kimun.ops.include/config-plan`; see the component interface." [& args] (apply impl/config-plan args))

(defn drift "Delegates to `kimun.ops.include/drift`; see the component interface." [& args] (apply impl/drift args))

(defn findings-summary "Delegates to `kimun.ops.include/findings-summary`; see the component interface." [& args] (apply impl/findings-summary args))

(defn git-out "Delegates to `kimun.ops.include/git-out`; see the component interface." [& args] (apply impl/git-out args))

(def include-file "Delegates to `kimun.ops.include/include-file`; see the component interface." impl/include-file)

(defn managed-block "Delegates to `kimun.ops.include/managed-block`; see the component interface." [& args] (apply impl/managed-block args))

(defn merge-block "Delegates to `kimun.ops.include/merge-block`; see the component interface." [& args] (apply impl/merge-block args))

(defn repo-root "Delegates to `kimun.ops.include/repo-root`; see the component interface." [& args] (apply impl/repo-root args))
