(ns kimun.notation.interface.spec-export
  "Public interface of the `notation` component sub-namespace `spec-export`: delegating wrappers over `kimun.notation.spec-export` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.notation.spec-export :as impl]))

(defn export-check "Delegates to `kimun.notation.spec-export/export-check`; see the component interface." [& args] (apply impl/export-check args))

(def projection-descriptor "Delegates to `kimun.notation.spec-export/projection-descriptor`; see the component interface." impl/projection-descriptor)

(defn spec-type "Delegates to `kimun.notation.spec-export/spec-type`; see the component interface." [& args] (apply impl/spec-type args))

(defn view->yaml "Delegates to `kimun.notation.spec-export/view->yaml`; see the component interface." [& args] (apply impl/view->yaml args))
