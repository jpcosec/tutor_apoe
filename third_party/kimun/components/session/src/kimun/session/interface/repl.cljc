(ns kimun.session.interface.repl
  "Public interface of the `session` component sub-namespace `repl`: delegating wrappers over `kimun.session.repl` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.session.repl :as impl]))

(defn eval-form "Delegates to `kimun.session.repl/eval-form`; see the component interface." [& args] (apply impl/eval-form args))

(defn eval-forms "Delegates to `kimun.session.repl/eval-forms`; see the component interface." [& args] (apply impl/eval-forms args))

(def help-entries "Delegates to `kimun.session.repl/help-entries`; see the component interface." impl/help-entries)
