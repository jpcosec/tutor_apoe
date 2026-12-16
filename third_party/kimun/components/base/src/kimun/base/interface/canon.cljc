(ns kimun.base.interface.canon
  "Public interface of the `base` component sub-namespace `canon`: delegating wrappers over `kimun.base.canon` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.base.canon :as impl]))

(def CanonicalHost "Delegates to `kimun.base.canon/CanonicalHost`; see the component interface." impl/CanonicalHost)

(defn canon-str "Delegates to `kimun.base.canon/canon-str`; see the component interface." [& args] (apply impl/canon-str args))

(defn digest "Delegates to `kimun.base.canon/digest`; see the component interface." [& args] (apply impl/digest args))

(defn normalize "Delegates to `kimun.base.canon/normalize`; see the component interface." [& args] (apply impl/normalize args))
