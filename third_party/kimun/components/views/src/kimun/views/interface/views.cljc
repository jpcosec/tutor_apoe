(ns kimun.views.interface.views
  "Public interface of the `views` component sub-namespace `views`: delegating wrappers over `kimun.views.views` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.views.views :as impl]))

(def projection-descriptor "Delegates to `kimun.views.views/projection-descriptor`; see the component interface." impl/projection-descriptor)

(defn relation-ancestors "Delegates to `kimun.views.views/relation-ancestors`; see the component interface." [& args] (apply impl/relation-ancestors args))

(defn relation-name "Delegates to `kimun.views.views/relation-name`; see the component interface." [& args] (apply impl/relation-name args))

(defn view-data "Delegates to `kimun.views.views/view-data`; see the component interface." [& args] (apply impl/view-data args))
