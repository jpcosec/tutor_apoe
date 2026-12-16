(ns kimun.code.interface.cli
  "Public interface of the `code` component sub-namespace `cli`: delegating wrappers over `kimun.code.cli` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.code.cli :as impl]))

(defn commands "Delegates to `kimun.code.cli/commands`; see the component interface." [& args] (apply impl/commands args))
