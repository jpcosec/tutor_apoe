(ns kimun.ports.interface.datalevin
  "Public interface of the `ports` component sub-namespace `datalevin`: delegating wrappers over `kimun.ports.datalevin` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ports.datalevin :as impl]))

(defn available? "Delegates to `kimun.ports.datalevin/available?`; see the component interface." [& args] (apply impl/available? args))

(defn clear-dbi! "Delegates to `kimun.ports.datalevin/clear-dbi!`; see the component interface." [& args] (apply impl/clear-dbi! args))

(defn close-conn "Delegates to `kimun.ports.datalevin/close-conn`; see the component interface." [& args] (apply impl/close-conn args))

(defn datalog-kv "Delegates to `kimun.ports.datalevin/datalog-kv`; see the component interface." [& args] (apply impl/datalog-kv args))

(defn get-kv "Delegates to `kimun.ports.datalevin/get-kv`; see the component interface." [& args] (apply impl/get-kv args))

(defn get-kv-range "Delegates to `kimun.ports.datalevin/get-kv-range`; see the component interface." [& args] (apply impl/get-kv-range args))

(defn open-conn "Delegates to `kimun.ports.datalevin/open-conn`; see the component interface." [& args] (apply impl/open-conn args))

(defn open-dbi! "Delegates to `kimun.ports.datalevin/open-dbi!`; see the component interface." [& args] (apply impl/open-dbi! args))

(defn pull "Delegates to `kimun.ports.datalevin/pull`; see the component interface." [& args] (apply impl/pull args))

(defn q "Delegates to `kimun.ports.datalevin/q`; see the component interface." [& args] (apply impl/q args))

(defn schema "Delegates to `kimun.ports.datalevin/schema`; see the component interface." [& args] (apply impl/schema args))

(defn transact! "Delegates to `kimun.ports.datalevin/transact!`; see the component interface." [& args] (apply impl/transact! args))

(defn transact-kv! "Delegates to `kimun.ports.datalevin/transact-kv!`; see the component interface." [& args] (apply impl/transact-kv! args))

(defn update-schema! "Delegates to `kimun.ports.datalevin/update-schema!`; see the component interface." [& args] (apply impl/update-schema! args))
