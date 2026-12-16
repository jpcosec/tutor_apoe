(ns kimun.pkg.interface.resolver
  "Public interface of the `pkg` component sub-namespace `resolver`: delegating wrappers over `kimun.pkg.resolver` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.pkg.resolver :as impl]))

(defn check-project "Delegates to `kimun.pkg.resolver/check-project`; see the component interface." [& args] (apply impl/check-project args))

(defn locked-clj-entries "Delegates to `kimun.pkg.resolver/locked-clj-entries`; see the component interface." [& args] (apply impl/locked-clj-entries args))
