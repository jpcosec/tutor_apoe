(ns kimun.markdown.interface.anchors
  "Public interface of the `markdown` component sub-namespace `anchors`: delegating wrappers over `kimun.markdown.anchors` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.markdown.anchors :as impl]))

(defn aligned-spans "Delegates to `kimun.markdown.anchors/aligned-spans`; see the component interface." [& args] (apply impl/aligned-spans args))

(defn anchors "Delegates to `kimun.markdown.anchors/anchors`; see the component interface." [& args] (apply impl/anchors args))

(def language "Delegates to `kimun.markdown.anchors/language`; see the component interface." impl/language)

(defn read-locator "Delegates to `kimun.markdown.anchors/read-locator`; see the component interface." [& args] (apply impl/read-locator args))

(defn resolve-anchor "Delegates to `kimun.markdown.anchors/resolve-anchor`; see the component interface." [& args] (apply impl/resolve-anchor args))

(defn span-anchor "Delegates to `kimun.markdown.anchors/span-anchor`; see the component interface." [& args] (apply impl/span-anchor args))
