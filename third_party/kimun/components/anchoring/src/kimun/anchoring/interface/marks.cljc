(ns kimun.anchoring.interface.marks
  "Public interface of the `anchoring` component sub-namespace `marks`: delegating wrappers over `kimun.anchoring.marks` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.anchoring.marks :as impl]))

(defn advance-marks "Delegates to `kimun.anchoring.marks/advance-marks`; see the component interface." [& args] (apply impl/advance-marks args))

(defn field-anchors "Delegates to `kimun.anchoring.marks/field-anchors`; see the component interface." [& args] (apply impl/field-anchors args))

(defn mark-states "Delegates to `kimun.anchoring.marks/mark-states`; see the component interface." [& args] (apply impl/mark-states args))
