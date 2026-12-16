(ns kimun.ops.interface.vocab
  "Public interface of the `ops` component sub-namespace `vocab`: delegating wrappers over `kimun.ops.vocab` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ops.vocab :as impl]))

(defn check-all "Delegates to `kimun.ops.vocab/check-all`; see the component interface." [& args] (apply impl/check-all args))

(defn compile! "Delegates to `kimun.ops.vocab/compile!`; see the component interface." [& args] (apply impl/compile! args))
