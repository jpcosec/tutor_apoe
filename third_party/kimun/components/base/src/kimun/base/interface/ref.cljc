(ns kimun.base.interface.ref
  "Public interface of the `base` component sub-namespace `ref`: delegating wrappers over `kimun.base.ref` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.base.ref :as impl]))

(defn endpoint-ref "Delegates to `kimun.base.ref/endpoint-ref`; see the component interface." [& args] (apply impl/endpoint-ref args))

(defn label "Delegates to `kimun.base.ref/label`; see the component interface." [& args] (apply impl/label args))

(defn node-id "Delegates to `kimun.base.ref/node-id`; see the component interface." [& args] (apply impl/node-id args))

(defn parse "Delegates to `kimun.base.ref/parse`; see the component interface." [& args] (apply impl/parse args))

(defn render "Delegates to `kimun.base.ref/render`; see the component interface." [& args] (apply impl/render args))
