(ns kimun.views.interface.traversal
  "Public interface of the `views` component sub-namespace `traversal`: delegating wrappers over `kimun.views.traversal` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.views.traversal :as impl]))

(defn neighborhood-by-direction "Delegates to `kimun.views.traversal/neighborhood-by-direction`; see the component interface." [& args] (apply impl/neighborhood-by-direction args))
