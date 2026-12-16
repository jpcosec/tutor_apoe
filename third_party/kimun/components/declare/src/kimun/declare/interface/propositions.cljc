(ns kimun.declare.interface.propositions
  "Public interface of the `declare` component sub-namespace `propositions`: delegating wrappers over `kimun.declare.propositions` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.declare.propositions :as impl]))

(defn about "Delegates to `kimun.declare.propositions/about`; see the component interface." [& args] (apply impl/about args))

(defn about-path "Delegates to `kimun.declare.propositions/about-path`; see the component interface." [& args] (apply impl/about-path args))

(defn members "Delegates to `kimun.declare.propositions/members`; see the component interface." [& args] (apply impl/members args))

(defn terms "Delegates to `kimun.declare.propositions/terms`; see the component interface." [& args] (apply impl/terms args))
