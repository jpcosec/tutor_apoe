(ns kimun.markdown.interface.render
  "Public interface of the `markdown` component sub-namespace `render`: delegating wrappers over `kimun.markdown.render` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.markdown.render :as impl]))

(defn render "Delegates to `kimun.markdown.render/render`; see the component interface." [& args] (apply impl/render args))
