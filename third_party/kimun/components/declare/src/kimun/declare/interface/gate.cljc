(ns kimun.declare.interface.gate
  "Public interface of the `declare` component sub-namespace `gate`: delegating wrappers over `kimun.declare.gate` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.declare.gate :as impl]))

(def canonical-relations "Delegates to `kimun.declare.gate/canonical-relations`; see the component interface." impl/canonical-relations)

(defn check-store-ns-args "Delegates to `kimun.declare.gate/check-store-ns-args`; see the component interface." [& args] (apply impl/check-store-ns-args args))

(def denied-symbols "Delegates to `kimun.declare.gate/denied-symbols`; see the component interface." impl/denied-symbols)

(defn ex->decl-error "Delegates to `kimun.declare.gate/ex->decl-error`; see the component interface." [& args] (apply impl/ex->decl-error args))

(defn expand-shape-key "Delegates to `kimun.declare.gate/expand-shape-key`; see the component interface." [& args] (apply impl/expand-shape-key args))

(defn load-vocab-source "Delegates to `kimun.declare.gate/load-vocab-source`; see the component interface." [& args] (apply impl/load-vocab-source args))

(def no-local-macro-syms "Delegates to `kimun.declare.gate/no-local-macro-syms`; see the component interface." impl/no-local-macro-syms)

(defn plan-tolerant-sources "Delegates to `kimun.declare.gate/plan-tolerant-sources`; see the component interface." [& args] (apply impl/plan-tolerant-sources args))

(defn scan-canon-usage "Delegates to `kimun.declare.gate/scan-canon-usage`; see the component interface." [& args] (apply impl/scan-canon-usage args))

(defn sha256-hex20 "Delegates to `kimun.declare.gate/sha256-hex20`; see the component interface." [& args] (apply impl/sha256-hex20 args))

(defn vocab-context? "Delegates to `kimun.declare.gate/vocab-context?`; see the component interface." [& args] (apply impl/vocab-context? args))

(def vocabulary-symbols "Delegates to `kimun.declare.gate/vocabulary-symbols`; see the component interface." impl/vocabulary-symbols)
