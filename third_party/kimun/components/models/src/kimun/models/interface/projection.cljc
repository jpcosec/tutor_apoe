(ns kimun.models.interface.projection
  "Public interface of the `models` component sub-namespace `projection`: delegating wrappers over `kimun.models.projection` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.models.projection :as impl]))

(defn assign-projection-files "Delegates to `kimun.models.projection/assign-projection-files`; see the component interface." [& args] (apply impl/assign-projection-files args))

(defn find-projection-for-path "Delegates to `kimun.models.projection/find-projection-for-path`; see the component interface." [& args] (apply impl/find-projection-for-path args))

(defn ingest-project "Delegates to `kimun.models.projection/ingest-project`; see the component interface." [& args] (apply impl/ingest-project args))

(defn linked-files "Delegates to `kimun.models.projection/linked-files`; see the component interface." [& args] (apply impl/linked-files args))

(defn projection-descriptor "Delegates to `kimun.models.projection/projection-descriptor`; see the component interface." [& args] (apply impl/projection-descriptor args))

(defn projection-rules "Delegates to `kimun.models.projection/projection-rules`; see the component interface." [& args] (apply impl/projection-rules args))

(defn render "Delegates to `kimun.models.projection/render`; see the component interface." [& args] (apply impl/render args))

(defn ring3-descriptor "Delegates to `kimun.models.projection/ring3-descriptor`; see the component interface." [& args] (apply impl/ring3-descriptor args))

(defn validate-projections! "Delegates to `kimun.models.projection/validate-projections!`; see the component interface." [& args] (apply impl/validate-projections! args))

(defn project-document "Delegates to `kimun.models.projection/project-document`; see the component interface. Used by the sldb sample packages." [& args] (apply impl/project-document args))
