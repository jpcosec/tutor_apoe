(ns kimun.ops.interface.declare
  "Public interface of the `ops` component sub-namespace `declare`: delegating wrappers over `kimun.ops.declare` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ops.declare :as impl]))

(defn about "Delegates to `kimun.ops.declare/about`; see the component interface." [& args] (apply impl/about args))

(defn add-form! "Delegates to `kimun.ops.declare/add-form!`; see the component interface." [& args] (apply impl/add-form! args))

(defn anchors "Delegates to `kimun.ops.declare/anchors`; see the component interface." [& args] (apply impl/anchors args))

(defn generate! "Delegates to `kimun.ops.declare/generate!`; see the component interface." [& args] (apply impl/generate! args))

(defn members "Delegates to `kimun.ops.declare/members`; see the component interface." [& args] (apply impl/members args))

(defn preview "Delegates to `kimun.ops.declare/preview`; see the component interface." [& args] (apply impl/preview args))

(defn read-files "Delegates to `kimun.ops.declare/read-files`; see the component interface." [& args] (apply impl/read-files args))

(defn remove-form! "Delegates to `kimun.ops.declare/remove-form!`; see the component interface." [& args] (apply impl/remove-form! args))

(defn terms "Delegates to `kimun.ops.declare/terms`; see the component interface." [& args] (apply impl/terms args))
