(ns kimun.code-mode.interface.code-mode
  "Public interface of the `code-mode` component sub-namespace `code-mode`: delegating wrappers over `kimun.code-mode.code-mode` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.code-mode.code-mode :as impl]))

(def max-output-bytes "Delegates to `kimun.code-mode.code-mode/max-output-bytes`; see the component interface." impl/max-output-bytes)

(def default-timeout-ms "Delegates to `kimun.code-mode.code-mode/default-timeout-ms`; see the component interface." impl/default-timeout-ms)

(def catalog "Delegates to `kimun.code-mode.code-mode/catalog`; see the component interface." impl/catalog)

(defn eval-code "Delegates to `kimun.code-mode.code-mode/eval-code`; see the component interface." [& args] (apply impl/eval-code args))
