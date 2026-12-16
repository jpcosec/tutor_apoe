(ns kimun.ops.interface.pkg
  "Public interface of the `ops` component sub-namespace `pkg`: delegating wrappers over `kimun.ops.pkg` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ops.pkg :as impl]))

(defn check-packages "Delegates to `kimun.ops.pkg/check-packages`; see the component interface." [& args] (apply impl/check-packages args))

(defn create-package! "Delegates to `kimun.ops.pkg/create-package!`; see the component interface." [& args] (apply impl/create-package! args))

(defn init-plugin-repo! "Delegates to `kimun.ops.pkg/init-plugin-repo!`; see the component interface." [& args] (apply impl/init-plugin-repo! args))

(defn parse-ring "Delegates to `kimun.ops.pkg/parse-ring`; see the component interface." [& args] (apply impl/parse-ring args))
