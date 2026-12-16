(ns kimun.action.interface.contributions
  "Public interface of the `action` component sub-namespace `contributions`: delegating wrappers over `kimun.action.contributions` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.action.contributions :as impl]))

(defn check "Delegates to `kimun.action.contributions/check`; see the component interface." [& args] (apply impl/check args))

(defn check-proposition "Delegates to `kimun.action.contributions/check-proposition`; see the component interface." [& args] (apply impl/check-proposition args))

(defn event "Delegates to `kimun.action.contributions/event`; see the component interface." [& args] (apply impl/event args))

(defn for-author "Delegates to `kimun.action.contributions/for-author`; see the component interface." [& args] (apply impl/for-author args))

(defn pending "Delegates to `kimun.action.contributions/pending`; see the component interface." [& args] (apply impl/pending args))

(defn proposal "Delegates to `kimun.action.contributions/proposal`; see the component interface." [& args] (apply impl/proposal args))

(defn read-log "Delegates to `kimun.action.contributions/read-log`; see the component interface." [& args] (apply impl/read-log args))

(defn render "Delegates to `kimun.action.contributions/render`; see the component interface." [& args] (apply impl/render args))
