(ns kimun.action.interface.hooks
  "Public interface of the `action` component sub-namespace `hooks`: delegating wrappers over `kimun.action.hooks` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.action.hooks :as impl]))

(defn acceptance "Delegates to `kimun.action.hooks/acceptance`; see the component interface." [& args] (apply impl/acceptance args))

(defn check-policy! "Delegates to `kimun.action.hooks/check-policy!`; see the component interface." [& args] (apply impl/check-policy! args))

(defn decide "Delegates to `kimun.action.hooks/decide`; see the component interface." [& args] (apply impl/decide args))

(defn dismissal "Delegates to `kimun.action.hooks/dismissal`; see the component interface." [& args] (apply impl/dismissal args))

(defn guard-write! "Delegates to `kimun.action.hooks/guard-write!`; see the component interface." [& args] (apply impl/guard-write! args))

(defn on-support "Delegates to `kimun.action.hooks/on-support`; see the component interface." [& args] (apply impl/on-support args))

(defn origin "Delegates to `kimun.action.hooks/origin`; see the component interface." [& args] (apply impl/origin args))

(defn policy-for "Delegates to `kimun.action.hooks/policy-for`; see the component interface." [& args] (apply impl/policy-for args))

(defn proposal-form "Delegates to `kimun.action.hooks/proposal-form`; see the component interface." [& args] (apply impl/proposal-form args))

(defn run! "Delegates to `kimun.action.hooks/run!`; see the component interface." [& args] (apply impl/run! args))

(defn select "Delegates to `kimun.action.hooks/select`; see the component interface." [& args] (apply impl/select args))

(defn session-ops "Delegates to `kimun.action.hooks/session-ops`; see the component interface." [& args] (apply impl/session-ops args))

(defn subject-classes "Delegates to `kimun.action.hooks/subject-classes`; see the component interface." [& args] (apply impl/subject-classes args))

(defn takes-subject? "Delegates to `kimun.action.hooks/takes-subject?`; see the component interface." [& args] (apply impl/takes-subject? args))
