(ns kimun.query.interface.datalog
  "Public interface of the `query` component sub-namespace `datalog`: delegating wrappers over `kimun.query.datalog` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.query.datalog :as impl]))

(defn apply-delta-to-indexes "Delegates to `kimun.query.datalog/apply-delta-to-indexes`; see the component interface." [& args] (apply impl/apply-delta-to-indexes args))

(def compact-base-schema "Delegates to `kimun.query.datalog/compact-base-schema`; see the component interface." impl/compact-base-schema)

(def compact-pull-attrs "Delegates to `kimun.query.datalog/compact-pull-attrs`; see the component interface." impl/compact-pull-attrs)

(defn compact-storage->db "Delegates to `kimun.query.datalog/compact-storage->db`; see the component interface." [& args] (apply impl/compact-storage->db args))

(defn datalog-q "Delegates to `kimun.query.datalog/datalog-q`; see the component interface." [& args] (apply impl/datalog-q args))

(defn db->compact-storage "Delegates to `kimun.query.datalog/db->compact-storage`; see the component interface." [& args] (apply impl/db->compact-storage args))

(defn db->datoms "Delegates to `kimun.query.datalog/db->datoms`; see the component interface." [& args] (apply impl/db->datoms args))

(defn db->tx-data "Delegates to `kimun.query.datalog/db->tx-data`; see the component interface." [& args] (apply impl/db->tx-data args))

(defn db-indexes "Delegates to `kimun.query.datalog/db-indexes`; see the component interface." [& args] (apply impl/db-indexes args))

(defn db-pull "Delegates to `kimun.query.datalog/db-pull`; see the component interface." [& args] (apply impl/db-pull args))

(def kimun-schema "Delegates to `kimun.query.datalog/kimun-schema`; see the component interface." impl/kimun-schema)

(defn pull-with-indexes "Delegates to `kimun.query.datalog/pull-with-indexes`; see the component interface." [& args] (apply impl/pull-with-indexes args))

(defn q "Delegates to `kimun.query.datalog/q`; see the component interface." [& args] (apply impl/q args))

(defn q-with-indexes "Delegates to `kimun.query.datalog/q-with-indexes`; see the component interface." [& args] (apply impl/q-with-indexes args))

(defn rewrite-query-for-compact "Delegates to `kimun.query.datalog/rewrite-query-for-compact`; see the component interface." [& args] (apply impl/rewrite-query-for-compact args))

(defn tx-maps->db "Delegates to `kimun.query.datalog/tx-maps->db`; see the component interface." [& args] (apply impl/tx-maps->db args))
