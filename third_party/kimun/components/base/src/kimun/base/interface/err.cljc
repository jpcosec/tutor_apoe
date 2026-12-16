(ns kimun.base.interface.err
  "Public interface of the `base` component sub-namespace `err`: delegating wrappers over `kimun.base.err` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.base.err :as impl]))

(defn raise "Delegates to `kimun.base.err/raise`; see the component interface." [& args] (apply impl/raise args))

(defmacro rescue "Delegates to `kimun.base.err/rescue`; see the component interface." [& args] `(impl/rescue ~@args))

(defmacro rescue-any "Delegates to `kimun.base.err/rescue-any`; see the component interface." [& args] `(impl/rescue-any ~@args))
