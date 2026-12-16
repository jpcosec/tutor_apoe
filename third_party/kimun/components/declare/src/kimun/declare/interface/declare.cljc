(ns kimun.declare.interface.declare
  "Public interface of the `declare` component sub-namespace `declare`: delegating wrappers over `kimun.declare.declare` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.declare.declare :as impl]))

(defn authored "Delegates to `kimun.declare.declare/authored`; see the component interface." [& args] (apply impl/authored args))

(defn build-decl-graph "Delegates to `kimun.declare.declare/build-decl-graph`; see the component interface." [& args] (apply impl/build-decl-graph args))

(defn count-forms "Delegates to `kimun.declare.declare/count-forms`; see the component interface." [& args] (apply impl/count-forms args))

(def eval-cache* "Delegates to `kimun.declare.declare/eval-cache*`; see the component interface." impl/eval-cache*)

(defn header-of "Delegates to `kimun.declare.declare/header-of`; see the component interface." [& args] (apply impl/header-of args))

(defn read-declarations "Delegates to `kimun.declare.declare/read-declarations`; see the component interface." [& args] (apply impl/read-declarations args))

(defn read-project "Delegates to `kimun.declare.declare/read-project`; see the component interface." [& args] (apply impl/read-project args))

(defn read-project-affected "Delegates to `kimun.declare.declare/read-project-affected`; see the component interface." [& args] (apply impl/read-project-affected args))

(defn read-project-tolerant "Delegates to `kimun.declare.declare/read-project-tolerant`; see the component interface." [& args] (apply impl/read-project-tolerant args))

(defn readers "Delegates to `kimun.declare.declare/readers`; see the component interface." [& args] (apply impl/readers args))

(defn recipes "Delegates to `kimun.declare.declare/recipes`; see the component interface." [& args] (apply impl/recipes args))

(defn generated-sets "Delegates to `kimun.declare.declare/generated-sets`; see the component interface." [& args] (apply impl/generated-sets args))

(defn strip-matching-form "Delegates to `kimun.declare.declare/strip-matching-form`; see the component interface." [& args] (apply impl/strip-matching-form args))

(defn validate-file-in-graph "Delegates to `kimun.declare.declare/validate-file-in-graph`; see the component interface." [& args] (apply impl/validate-file-in-graph args))
