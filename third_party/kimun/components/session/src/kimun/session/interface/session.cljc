(ns kimun.session.interface.session
  "Public interface of the `session` component sub-namespace `session`: delegating wrappers over `kimun.session.session` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.session.session :as impl]))


(defn apply-incremental! "Delegates to `kimun.session.session/apply-incremental!`; see the component interface." [& args] (apply impl/apply-incremental! args))

(defn close! "Delegates to `kimun.session.session/close!`; see the component interface." [& args] (apply impl/close! args))

(defn dispatch! "Delegates to `kimun.session.session/dispatch!`; see the component interface." [& args] (apply impl/dispatch! args))

(defn ensure-vocab! "Delegates to `kimun.session.session/ensure-vocab!`; see the component interface." [& args] (apply impl/ensure-vocab! args))

(defn eval! "Delegates to `kimun.session.session/eval!`; see the component interface." [& args] (apply impl/eval! args))

(defn hook-fn "Delegates to `kimun.session.session/hook-fn`; see the component interface." [& args] (apply impl/hook-fn args))

(defn open "Delegates to `kimun.session.session/open`; see the component interface." [& args] (apply impl/open args))

(defn reload! "Delegates to `kimun.session.session/reload!`; see the component interface." [& args] (apply impl/reload! args))

(defn snapshot "Delegates to `kimun.session.session/snapshot`; see the component interface." [& args] (apply impl/snapshot args))

(defn transact! "Delegates to `kimun.session.session/transact!`; see the component interface." [& args] (apply impl/transact! args))

(defn with-shape-violations-fn "Delegates to `kimun.session.session/with-shape-violations-fn`; see the component interface." [& args] (apply impl/with-shape-violations-fn args))
