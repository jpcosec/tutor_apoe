(ns kimun.views.interface.model
  "Public interface of the `views` component sub-namespace `model`: delegating wrappers over `kimun.views.model` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.views.model :as impl]))

(defn add-node "Delegates to `kimun.views.model/add-node`; see the component interface." [& args] (apply impl/add-node args))

(defn adjacency "Delegates to `kimun.views.model/adjacency`; see the component interface." [& args] (apply impl/adjacency args))

(defn authored "Delegates to `kimun.views.model/authored`; see the component interface." [& args] (apply impl/authored args))

(defn collapsed "Delegates to `kimun.views.model/collapsed`; see the component interface." [& args] (apply impl/collapsed args))

(defn doc-id "Delegates to `kimun.views.model/doc-id`; see the component interface." [& args] (apply impl/doc-id args))

(defn from-triples "Delegates to `kimun.views.model/from-triples`; see the component interface." [& args] (apply impl/from-triples args))

(defn graph "Delegates to `kimun.views.model/graph`; see the component interface." [& args] (apply impl/graph args))

(defn has-node? "Delegates to `kimun.views.model/has-node?`; see the component interface." [& args] (apply impl/has-node? args))

(defn model-id "Delegates to `kimun.views.model/model-id`; see the component interface." [& args] (apply impl/model-id args))

(defn node-ids "Delegates to `kimun.views.model/node-ids`; see the component interface." [& args] (apply impl/node-ids args))

(defn node-type "Delegates to `kimun.views.model/node-type`; see the component interface." [& args] (apply impl/node-type args))

(defn present "Delegates to `kimun.views.model/present`; see the component interface." [& args] (apply impl/present args))

(defn relation-label "Delegates to `kimun.views.model/relation-label`; see the component interface." [& args] (apply impl/relation-label args))

(defn section-id "Delegates to `kimun.views.model/section-id`; see the component interface." [& args] (apply impl/section-id args))

(defn store-id "Delegates to `kimun.views.model/store-id`; see the component interface." [& args] (apply impl/store-id args))

(defn tag-id "Delegates to `kimun.views.model/tag-id`; see the component interface." [& args] (apply impl/tag-id args))

(defn undirected-neighbors "Delegates to `kimun.views.model/undirected-neighbors`; see the component interface." [& args] (apply impl/undirected-neighbors args))

(defn view "Delegates to `kimun.views.model/view`; see the component interface." [& args] (apply impl/view args))
