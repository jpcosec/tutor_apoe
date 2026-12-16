(ns kimun.rdf.interface.vocab
  "Public interface of the `rdf` component sub-namespace `vocab`: delegating wrappers over `kimun.rdf.vocab` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.rdf.vocab :as impl]))

(defn compile-vocab "Delegates to `kimun.rdf.vocab/compile-vocab`; see the component interface." [& args] (apply impl/compile-vocab args))

(defn read-declared-relations "Delegates to `kimun.rdf.vocab/read-declared-relations`; see the component interface." [& args] (apply impl/read-declared-relations args))
