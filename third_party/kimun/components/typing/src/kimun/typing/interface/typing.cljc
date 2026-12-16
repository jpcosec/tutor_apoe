(ns kimun.typing.interface.typing
  "Public interface of the `typing` component sub-namespace `typing`: delegating wrappers over `kimun.typing.typing` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.typing.typing :as impl]))

(defn resolve-texts "Delegates to `kimun.typing.typing/resolve-texts`; see the component interface." [& args] (apply impl/resolve-texts args))

(defn validate "Delegates to `kimun.typing.typing/validate`; see the component interface." [& args] (apply impl/validate args))
