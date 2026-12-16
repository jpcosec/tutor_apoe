(ns kimun.session.interface.engine
  "Public interface of the `session` component sub-namespace `engine`: delegating wrappers over `kimun.session.engine` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.session.engine :as impl]))

(def EngineStore "Delegates to `kimun.session.engine/EngineStore`; see the component interface." impl/EngineStore)

(defn apply-delta! "Delegates to `kimun.session.engine/apply-delta!`; see the component interface." [& args] (apply impl/apply-delta! args))

(defn close-engine! "Delegates to `kimun.session.engine/close-engine!`; see the component interface." [& args] (apply impl/close-engine! args))

(defn compact-dir! "Delegates to `kimun.session.engine/compact-dir!`; see the component interface." [& args] (apply impl/compact-dir! args))

(defn compute-watermark "Delegates to `kimun.session.engine/compute-watermark`; see the component interface." [& args] (apply impl/compute-watermark args))

(defn datalevin-available? "Delegates to `kimun.session.engine/datalevin-available?`; see the component interface." [& args] (apply impl/datalevin-available? args))

(defn diff-watermarks "Delegates to `kimun.session.engine/diff-watermarks`; see the component interface." [& args] (apply impl/diff-watermarks args))

(defn engine-kind "Delegates to `kimun.session.engine/engine-kind`; see the component interface." [& args] (apply impl/engine-kind args))

(defn hydrate-db "Delegates to `kimun.session.engine/hydrate-db`; see the component interface." [& args] (apply impl/hydrate-db args))

(defn list-activities "Delegates to `kimun.session.engine/list-activities`; see the component interface." [& args] (apply impl/list-activities args))

(defn load-engine-configs "Delegates to `kimun.session.engine/load-engine-configs`; see the component interface." [& args] (apply impl/load-engine-configs args))

(defn make-datalevin-engine "Delegates to `kimun.session.engine/make-datalevin-engine`; see the component interface." [& args] (apply impl/make-datalevin-engine args))

(defn open-warm! "Delegates to `kimun.session.engine/open-warm!`; see the component interface." [& args] (apply impl/open-warm! args))

(defn prov-activity "Delegates to `kimun.session.engine/prov-activity`; see the component interface." [& args] (apply impl/prov-activity args))

(defn read-watermark "Delegates to `kimun.session.engine/read-watermark`; see the component interface." [& args] (apply impl/read-watermark args))

(defn query-engine "Delegates to `kimun.session.engine/query-engine` (EngineStore protocol method); see the component interface. Used by the multiprocess session fixture." [& args] (apply impl/query-engine args))
