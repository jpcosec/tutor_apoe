(ns kimun.graph.interface.db
  "Public interface of the `graph` component sub-namespace `db`: delegating wrappers over `kimun.graph.db` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.graph.db :as impl]))

(defn about "Delegates to `kimun.graph.db/about`; see the component interface." [& args] (apply impl/about args))

(defn about-path "Delegates to `kimun.graph.db/about-path`; see the component interface." [& args] (apply impl/about-path args))

(defn check-hook-spec "Delegates to `kimun.graph.db/check-hook-spec`; see the component interface." [& args] (apply impl/check-hook-spec args))

(defn check-projection-spec "Delegates to `kimun.graph.db/check-projection-spec`; see the component interface." [& args] (apply impl/check-projection-spec args))

(defn check-view-spec "Delegates to `kimun.graph.db/check-view-spec`; see the component interface." [& args] (apply impl/check-view-spec args))

(defn commands "Delegates to `kimun.graph.db/commands`; see the component interface." [& args] (apply impl/commands args))

(defn contexts "Delegates to `kimun.graph.db/contexts`; see the component interface." [& args] (apply impl/contexts args))

(defn empty-db "Delegates to `kimun.graph.db/empty-db`; see the component interface." [& args] (apply impl/empty-db args))

(defn hooks "Delegates to `kimun.graph.db/hooks`; see the component interface." [& args] (apply impl/hooks args))

(def hows "Delegates to `kimun.graph.db/hows`; see the component interface." impl/hows)

(defn plugins "Delegates to `kimun.graph.db/plugins`; see the component interface." [& args] (apply impl/plugins args))

(defn projections "Delegates to `kimun.graph.db/projections`; see the component interface." [& args] (apply impl/projections args))

(defn prop-source-file "Delegates to `kimun.graph.db/prop-source-file`; see the component interface." [& args] (apply impl/prop-source-file args))

(defn proposition-id "Delegates to `kimun.graph.db/proposition-id`; see the component interface." [& args] (apply impl/proposition-id args))

(defn q "Delegates to `kimun.graph.db/q`; see the component interface." [& args] (apply impl/q args))

(defn relations "Delegates to `kimun.graph.db/relations`; see the component interface." [& args] (apply impl/relations args))

(defn retract-source-files "Delegates to `kimun.graph.db/retract-source-files`; see the component interface." [& args] (apply impl/retract-source-files args))

(defn store-links "Delegates to `kimun.graph.db/store-links`; see the component interface." [& args] (apply impl/store-links args))

(defn store-namespace "Delegates to `kimun.graph.db/store-namespace`; see the component interface." [& args] (apply impl/store-namespace args))

(defn summary "Delegates to `kimun.graph.db/summary`; see the component interface." [& args] (apply impl/summary args))

(defn terms "Delegates to `kimun.graph.db/terms`; see the component interface." [& args] (apply impl/terms args))

(defn transact "Delegates to `kimun.graph.db/transact`; see the component interface." [& args] (apply impl/transact args))

(defn type-bindings "Delegates to `kimun.graph.db/type-bindings`; see the component interface." [& args] (apply impl/type-bindings args))

(defn typed-nodes "Delegates to `kimun.graph.db/typed-nodes`; see the component interface." [& args] (apply impl/typed-nodes args))

(defn types "Delegates to `kimun.graph.db/types`; see the component interface." [& args] (apply impl/types args))

(defn views "Delegates to `kimun.graph.db/views`; see the component interface." [& args] (apply impl/views args))
