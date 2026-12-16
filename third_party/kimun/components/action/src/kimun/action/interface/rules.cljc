(ns kimun.action.interface.rules
  "Public interface of the `action` component sub-namespace `rules`: delegating wrappers over `kimun.action.rules` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.action.rules :as impl]))

(defn check-rule "Delegates to `kimun.action.rules/check-rule`; see the component interface." [& args] (apply impl/check-rule args))

(defn plan-actions "Delegates to `kimun.action.rules/plan-actions`; see the component interface." [& args] (apply impl/plan-actions args))
