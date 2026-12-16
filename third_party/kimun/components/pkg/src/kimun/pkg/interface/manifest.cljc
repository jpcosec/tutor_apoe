(ns kimun.pkg.interface.manifest
  "Public interface of the `pkg` component sub-namespace `manifest`: delegating wrappers over `kimun.pkg.manifest` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.pkg.manifest :as impl]))

(defn sha256-str "Delegates to `kimun.pkg.manifest/sha256-str`; see the component interface." [& args] (apply impl/sha256-str args))

(def valid-rings "Delegates to `kimun.pkg.manifest/valid-rings`; see the component interface." impl/valid-rings)
