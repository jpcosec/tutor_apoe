(ns kimun.pkg.interface.scaffold
  "Public interface of the `pkg` component sub-namespace `scaffold`: delegating wrappers over `kimun.pkg.scaffold` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.pkg.scaffold :as impl]))

(defn scaffold-files "Delegates to `kimun.pkg.scaffold/scaffold-files`; see the component interface." [& args] (apply impl/scaffold-files args))

(defn scaffold-plugin-repo "Delegates to `kimun.pkg.scaffold/scaffold-plugin-repo`; see the component interface." [& args] (apply impl/scaffold-plugin-repo args))
