(ns kimun.ops.interface.models
  "Public interface of the `ops` component sub-namespace `models`: delegating wrappers over `kimun.ops.models` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ops.models :as impl]))

(defn assign-files "Delegates to `kimun.ops.models/assign-files`; see the component interface." [& args] (apply impl/assign-files args))

(defn descriptor "Delegates to `kimun.ops.models/descriptor`; see the component interface." [& args] (apply impl/descriptor args))

(defn digest "Delegates to `kimun.ops.models/digest`; see the component interface." [& args] (apply impl/digest args))

(defn extract "Delegates to `kimun.ops.models/extract`; see the component interface." [& args] (apply impl/extract args))

(defn extract-raw "Delegates to `kimun.ops.models/extract-raw`; see the component interface." [& args] (apply impl/extract-raw args))

(defn headings "Delegates to `kimun.ops.models/headings`; see the component interface." [& args] (apply impl/headings args))

(defn linked-projection "Delegates to `kimun.ops.models/linked-projection`; see the component interface." [& args] (apply impl/linked-projection args))

(defn normalize-path "Delegates to `kimun.ops.models/normalize-path`; see the component interface." [& args] (apply impl/normalize-path args))

(defn raw-fields "Delegates to `kimun.ops.models/raw-fields`; see the component interface." [& args] (apply impl/raw-fields args))

(defn render "Delegates to `kimun.ops.models/render`; see the component interface." [& args] (apply impl/render args))

(defn rev-fields "Delegates to `kimun.ops.models/rev-fields`; see the component interface." [& args] (apply impl/rev-fields args))

(defn session-db "Delegates to `kimun.ops.models/session-db`; see the component interface." [& args] (apply impl/session-db args))

(defn validate "Delegates to `kimun.ops.models/validate`; see the component interface." [& args] (apply impl/validate args))

(defn validate-descriptor! "Delegates to `kimun.ops.models/validate-descriptor!`; see the component interface." [& args] (apply impl/validate-descriptor! args))
