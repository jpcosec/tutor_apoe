(ns kimun.notation.interface.spec-read
  "Public interface of the `notation` component sub-namespace `spec-read`: delegating wrappers over `kimun.notation.spec-read` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.notation.spec-read :as impl]))

(defn read-spec "Delegates to `kimun.notation.spec-read/read-spec`; see the component interface." [& args] (apply impl/read-spec args))
