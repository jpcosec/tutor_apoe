(ns kimun.notation.interface.notation
  "Public interface of the `notation` component sub-namespace `notation`: delegating wrappers over `kimun.notation.notation` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.notation.notation :as impl]))

(defn catalog "Delegates to `kimun.notation.notation/catalog`; see the component interface." [& args] (apply impl/catalog args))

(defn default-id "Delegates to `kimun.notation.notation/default-id`; see the component interface." [& args] (apply impl/default-id args))

(defn notation "Delegates to `kimun.notation.notation/notation`; see the component interface." [& args] (apply impl/notation args))

(defn read-notation "Delegates to `kimun.notation.notation/read-notation`; see the component interface." [& args] (apply impl/read-notation args))

(defn resolve-view "Delegates to `kimun.notation.notation/resolve-view`; see the component interface." [& args] (apply impl/resolve-view args))
