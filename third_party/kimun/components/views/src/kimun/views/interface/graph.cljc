(ns kimun.views.interface.graph
  "Public interface of the `views` component sub-namespace `graph`: delegating wrappers over `kimun.views.graph` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.views.graph :as impl]))

(defn db->graph "Delegates to `kimun.views.graph/db->graph`; see the component interface." [& args] (apply impl/db->graph args))
