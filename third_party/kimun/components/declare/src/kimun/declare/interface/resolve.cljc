(ns kimun.declare.interface.resolve
  "Public interface of the `declare` component sub-namespace `resolve`: delegating wrappers over `kimun.declare.resolve` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.declare.resolve :as impl]))

(defn ambiguous-prefix-prelude "Delegates to `kimun.declare.resolve/ambiguous-prefix-prelude`; see the component interface." [& args] (apply impl/ambiguous-prefix-prelude args))

(defn arg-form "Delegates to `kimun.declare.resolve/arg-form`; see the component interface." [& args] (apply impl/arg-form args))

(defn auto-rel-prelude "Delegates to `kimun.declare.resolve/auto-rel-prelude`; see the component interface." [& args] (apply impl/auto-rel-prelude args))

(defn build-scope "Delegates to `kimun.declare.resolve/build-scope`; see the component interface." [& args] (apply impl/build-scope args))

(defn defined-terms-of "Delegates to `kimun.declare.resolve/defined-terms-of`; see the component interface." [& args] (apply impl/defined-terms-of args))

(defn expand-projection-spec "Delegates to `kimun.declare.resolve/expand-projection-spec`; see the component interface." [& args] (apply impl/expand-projection-spec args))

(defn expand-shape-val "Delegates to `kimun.declare.resolve/expand-shape-val`; see the component interface." [& args] (apply impl/expand-shape-val args))

(defn load-default-prefixes "Delegates to `kimun.declare.resolve/load-default-prefixes`; see the component interface." [& args] (apply impl/load-default-prefixes args))

(defn name-arg-form "Delegates to `kimun.declare.resolve/name-arg-form`; see the component interface." [& args] (apply impl/name-arg-form args))

(defn resolve-name "Delegates to `kimun.declare.resolve/resolve-name`; see the component interface." [& args] (apply impl/resolve-name args))

(defn resolve-query-pattern "Delegates to `kimun.declare.resolve/resolve-query-pattern`; see the component interface." [& args] (apply impl/resolve-query-pattern args))

(defn scan-local-defs "Delegates to `kimun.declare.resolve/scan-local-defs`; see the component interface." [& args] (apply impl/scan-local-defs args))

(defn scoped-bindings "Delegates to `kimun.declare.resolve/scoped-bindings`; see the component interface." [& args] (apply impl/scoped-bindings args))
