(ns kimun.models.interface.render
  "Public interface of the `models` component sub-namespace `render`: delegating wrappers over `kimun.models.render` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.models.render :as impl]))

(defn render "Delegates to `kimun.models.render/render`; see the component interface." [& args] (apply impl/render args))
