(ns kimun.graph.interface.literal
  "Public interface of the `graph` component sub-namespace `literal`: delegating wrappers over `kimun.graph.literal` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.graph.literal :as impl]))

(defn check "Delegates to `kimun.graph.literal/check`; see the component interface." [& args] (apply impl/check args))

(defn check-iri "Delegates to `kimun.graph.literal/check-iri`; see the component interface." [& args] (apply impl/check-iri args))

(def datatypes "Delegates to `kimun.graph.literal/datatypes`; see the component interface." impl/datatypes)

(defn form "Delegates to `kimun.graph.literal/form`; see the component interface." [& args] (apply impl/form args))

(defn iri-str? "Delegates to `kimun.graph.literal/iri-str?`; see the component interface." [& args] (apply impl/iri-str? args))

(defn tag-reader "Delegates to `kimun.graph.literal/tag-reader`; see the component interface." [& args] (apply impl/tag-reader args))

(defn typed? "Delegates to `kimun.graph.literal/typed?`; see the component interface." [& args] (apply impl/typed? args))
