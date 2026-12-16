(ns kimun.projection.interface.write
  "Public interface of the `projection` component sub-namespace `write`: delegating wrappers over `kimun.projection.write` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.projection.write :as impl]))

(defn content-hash "Delegates to `kimun.projection.write/content-hash`; see the component interface." [& args] (apply impl/content-hash args))

(defn file-hash "Delegates to `kimun.projection.write/file-hash`; see the component interface." [& args] (apply impl/file-hash args))

(defn save! "Delegates to `kimun.projection.write/save!`; see the component interface." [& args] (apply impl/save! args))

(defn save-many! "Delegates to `kimun.projection.write/save-many!`; see the component interface." [& args] (apply impl/save-many! args))

(defn with-write-lock! "Delegates to `kimun.projection.write/with-write-lock!`; see the component interface." [& args] (apply impl/with-write-lock! args))
