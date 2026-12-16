(ns kimun.declare.interface.include
  "Public interface of the `declare` component sub-namespace `include`: delegating wrappers over `kimun.declare.include` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.declare.include :as impl]))

(defn compile-glob "Delegates to `kimun.declare.include/compile-glob`; see the component interface." [& args] (apply impl/compile-glob args))

(defn diff "Delegates to `kimun.declare.include/diff`; see the component interface." [& args] (apply impl/diff args))

(defn managed-globs "Delegates to `kimun.declare.include/managed-globs`; see the component interface." [& args] (apply impl/managed-globs args))

(defn normalize-path "Delegates to `kimun.declare.include/normalize-path`; see the component interface." [& args] (apply impl/normalize-path args))

(defn parse "Delegates to `kimun.declare.include/parse`; see the component interface." [& args] (apply impl/parse args))

(defn plan "Delegates to `kimun.declare.include/plan`; see the component interface." [& args] (apply impl/plan args))
