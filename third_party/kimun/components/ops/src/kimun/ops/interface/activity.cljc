(ns kimun.ops.interface.activity
  "Public interface of the `ops` component sub-namespace `activity`: delegating
   wrappers over `kimun.ops.activity` for the vars used outside the component."
  (:refer-clojure :exclude [revert!])
  (:require [kimun.ops.activity :as impl]))

(defn record-write! "Delegates to `kimun.ops.activity/record-write!`; see the component interface." [& args] (apply impl/record-write! args))
(defn delete-file! "Delegates to `kimun.ops.activity/delete-file!`; see the component interface." [& args] (apply impl/delete-file! args))
(defn revert! "Delegates to `kimun.ops.activity/revert!`; see the component interface." [& args] (apply impl/revert! args))
(defn activities "Delegates to `filter-activities`; see the component interface." [& args] (apply impl/filter-activities args))
(defn filter-activities "Delegates to `kimun.ops.activity/filter-activities`; see the component interface." [& args] (apply impl/filter-activities args))
(defn activity "Delegates to `kimun.ops.activity/activity`; see the component interface." [& args] (apply impl/activity args))
(defn read-activities "Delegates to `kimun.ops.activity/read-activities`; see the component interface." [& args] (apply impl/read-activities args))
(defn blob-bytes "Delegates to `kimun.ops.activity/blob-bytes`; see the component interface." [& args] (apply impl/blob-bytes args))
(defn resolve-entry "Delegates to `kimun.ops.activity/resolve-entry`; see the component interface." [& args] (apply impl/resolve-entry args))
(defn outside-project? "Delegates to `kimun.ops.activity/outside-project?`; see the component interface." [& args] (apply impl/outside-project? args))
(defn mirror-activity! "Delegates to `kimun.ops.activity/mirror-activity!`; see the component interface." [& args] (apply impl/mirror-activity! args))
(defn rebuild-mirror! "Delegates to `kimun.ops.activity/rebuild-mirror!`; see the component interface." [& args] (apply impl/rebuild-mirror! args))
(defn unified-diff "Delegates to `kimun.ops.activity/unified-diff`; see the component interface." [& args] (apply impl/unified-diff args))
(defn include-external-roots "Delegates to `kimun.ops.activity/include-external-roots`; see the component interface." [& args] (apply impl/include-external-roots args))
