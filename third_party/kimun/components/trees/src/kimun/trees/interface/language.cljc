(ns kimun.trees.interface.language
  "Public interface of the `trees` component sub-namespace `language`: delegating wrappers over `kimun.trees.language` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.trees.language :as impl]))

(defn accepting "Delegates to `kimun.trees.language/accepting`; see the component interface." [& args] (apply impl/accepting args))

(defn bad-locator "Delegates to `kimun.trees.language/bad-locator`; see the component interface." [& args] (apply impl/bad-locator args))

(defn check-all "Delegates to `kimun.trees.language/check-all`; see the component interface." [& args] (apply impl/check-all args))

(defn malformed "Delegates to `kimun.trees.language/malformed`; see the component interface." [& args] (apply impl/malformed args))

(defn unaccepted-reader "Delegates to `kimun.trees.language/unaccepted-reader`; see the component interface." [& args] (apply impl/unaccepted-reader args))
