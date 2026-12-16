(ns kimun.ops.interface.detector
  "Public interface of the `ops` component sub-namespace `detector`: delegating wrappers over `kimun.ops.detector` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ops.detector :as impl]))

(defn close-detector! "Delegates to `kimun.ops.detector/close-detector!`; see the component interface." [& args] (apply impl/close-detector! args))

(defn detector-status "Delegates to `kimun.ops.detector/detector-status`; see the component interface." [& args] (apply impl/detector-status args))

(defn open-detector "Delegates to `kimun.ops.detector/open-detector`; see the component interface." [& args] (apply impl/open-detector args))

(defn tick! "Delegates to `kimun.ops.detector/tick!`; see the component interface." [& args] (apply impl/tick! args))
