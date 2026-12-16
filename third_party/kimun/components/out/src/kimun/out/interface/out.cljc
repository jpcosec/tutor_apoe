(ns kimun.out.interface.out
  "Public interface of the `out` component sub-namespace `out`: delegating wrappers over `kimun.out.out` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.out.out :as impl]))

(defn type-name "Delegates to `kimun.out.out/type-name`; see the component interface." [& args] (apply impl/type-name args))

(defn ok "Delegates to `kimun.out.out/ok`; see the component interface." [& args] (apply impl/ok args))

(defn failure "Delegates to `kimun.out.out/failure`; see the component interface." [& args] (apply impl/failure args))

(defn exit-code "Delegates to `kimun.out.out/exit-code`; see the component interface." [& args] (apply impl/exit-code args))

(defn emit "Delegates to `kimun.out.out/emit`; see the component interface." [& args] (apply impl/emit args))
