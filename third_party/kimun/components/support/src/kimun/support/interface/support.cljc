(ns kimun.support.interface.support
  "Public interface of the `support` component sub-namespace `support`: delegating wrappers over `kimun.support.support` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.support.support :as impl]))

(defn anchor-status "Delegates to `kimun.support.support/anchor-status`; see the component interface." [& args] (apply impl/anchor-status args))

(defn certainty "Delegates to `kimun.support.support/certainty`; see the component interface." [& args] (apply impl/certainty args))

(defn compared-rows "Delegates to `kimun.support.support/compared-rows`; see the component interface." [& args] (apply impl/compared-rows args))

(defn consequences "Delegates to `kimun.support.support/consequences`; see the component interface." [& args] (apply impl/consequences args))

(defn latest-replaces "Delegates to `kimun.support.support/latest-replaces`; see the component interface." [& args] (apply impl/latest-replaces args))

(defn reanchor-form "Delegates to `kimun.support.support/reanchor-form`; see the component interface." [& args] (apply impl/reanchor-form args))

(defn replaced-ids "Delegates to `kimun.support.support/replaced-ids`; see the component interface." [& args] (apply impl/replaced-ids args))

(defn standing "Delegates to `kimun.support.support/standing`; see the component interface." [& args] (apply impl/standing args))

(defn zone "Delegates to `kimun.support.support/zone`; see the component interface." [& args] (apply impl/zone args))
