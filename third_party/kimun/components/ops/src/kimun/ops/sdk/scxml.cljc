(ns kimun.ops.sdk.scxml
  "SCXML state machine operations of the Kernel SDK: machines, current state, transitions, retraction hooks, undo and change checks."
  (:require [kimun.scxml.interface :as scxml]))

(defn fns
  "The `scxml` entries of the SDK map (`kimun.ops.sdk/make-sdk-fns`). `ctx` holds the
   project `:root`, `:current-db` (live db thunk), `:read-now`, `:ensure-writable!`,
   `:session-box` and `:repo-files` (project file list thunk)."
  [{:keys [root current-db read-now ensure-writable! session-box repo-files]}]
  (let [_ nil]
    {'scxml-machines
     (fn [] (scxml/machines (current-db)))

     'scxml-current-state
     (fn
       ([node]
        (let [db (current-db)]
          (first (keep (fn [mid]
                         (when-let [s (scxml/current-state db mid node)]
                           {:machine mid :state s}))
                       (scxml/machine-ids db)))))
       ([machine-id node]
        (scxml/current-state (current-db) machine-id node)))

     'scxml-transition
     (fn
       ([machine-id node event]
        (scxml/transition (current-db) machine-id node event {}))
       ([machine-id node event opts]
        (scxml/transition (current-db) machine-id node event (or opts {}))))

     'scxml-on-retract
     (fn
       ([machine-id node]
        (scxml/on-retract (current-db) machine-id node {}))
       ([machine-id node opts]
        (scxml/on-retract (current-db) machine-id node (or opts {}))))

     'scxml-undo
     (fn
       ([prop] (scxml/undo (current-db) prop nil))
       ([prop opts] (scxml/undo (current-db) prop opts)))

     'scxml-check-change
     (fn [before after]
       (scxml/check-changes before after))}))
