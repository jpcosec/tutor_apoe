(ns kimun.declare.interface.authoring
  "Public interface of the `declare` component sub-namespace `authoring`: delegating wrappers over `kimun.declare.authoring` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.declare.authoring :as impl]))

(defn declaration-files "Delegates to `kimun.declare.authoring/declaration-files`; see the component interface." [& args] (apply impl/declaration-files args))

(defn decompose-document "Delegates to `kimun.declare.authoring/decompose-document`; see the component interface." [& args] (apply impl/decompose-document args))

(defn extract-block "Delegates to `kimun.declare.authoring/extract-block`; see the component interface." [& args] (apply impl/extract-block args))

(defn move-block "Delegates to `kimun.declare.authoring/move-block`; see the component interface." [& args] (apply impl/move-block args))

(defn normalize-rel-path "Delegates to `kimun.declare.authoring/normalize-rel-path`; see the component interface." [& args] (apply impl/normalize-rel-path args))

(defn recompose-document "Delegates to `kimun.declare.authoring/recompose-document`; see the component interface." [& args] (apply impl/recompose-document args))

(defn safe-project-path "Delegates to `kimun.declare.authoring/safe-project-path`; see the component interface." [& args] (apply impl/safe-project-path args))

(defn save-document! "Delegates to `kimun.declare.authoring/save-document!`; see the component interface." [& args] (apply impl/save-document! args))

(defn save-documents! "Delegates to `kimun.declare.authoring/save-documents!`; see the component interface." [& args] (apply impl/save-documents! args))

(defn unwrap-block "Delegates to `kimun.declare.authoring/unwrap-block`; see the component interface." [& args] (apply impl/unwrap-block args))

(defn wrap-block "Delegates to `kimun.declare.authoring/wrap-block`; see the component interface." [& args] (apply impl/wrap-block args))

(defn classify-kind "Delegates to `kimun.declare.authoring/classify-kind`; see the component interface." [& args] (apply impl/classify-kind args))
