(ns kimun.code.interface.anchors
  "Public interface of the `code` component sub-namespace `anchors`: delegating wrappers over `kimun.code.anchors` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.code.anchors :as impl]))

(defn code-outline "Delegates to `kimun.code.anchors/code-outline`; see the component interface." [& args] (apply impl/code-outline args))

(defn field-child "Delegates to `kimun.code.anchors/field-child`; see the component interface." [& args] (apply impl/field-child args))

(def languages "Delegates to `kimun.code.anchors/languages`; see the component interface." impl/languages)

(defn named-children "Delegates to `kimun.code.anchors/named-children`; see the component interface." [& args] (apply impl/named-children args))

(defn node-text "Delegates to `kimun.code.anchors/node-text`; see the component interface." [& args] (apply impl/node-text args))

(defn parse "Delegates to `kimun.code.anchors/parse`; see the component interface." [& args] (apply impl/parse args))

(defn span-lines "Delegates to `kimun.code.anchors/span-lines`; see the component interface." [& args] (apply impl/span-lines args))

(defn table-for "Delegates to `kimun.code.anchors/table-for`; see the component interface." [& args] (apply impl/table-for args))

(defn top-level-blocks "Delegates to `kimun.code.anchors/top-level-blocks`; see the component interface." [& args] (apply impl/top-level-blocks args))
