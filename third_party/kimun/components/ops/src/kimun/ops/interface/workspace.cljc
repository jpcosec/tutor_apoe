(ns kimun.ops.interface.workspace
  "Public interface of the `ops` component sub-namespace `workspace`: delegating wrappers over `kimun.ops.workspace` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ops.workspace :as impl]))

(defn close-sessions! "Delegates to `kimun.ops.workspace/close-sessions!`; see the component interface." [& args] (apply impl/close-sessions! args))

(defn current-signature! "Delegates to `kimun.ops.workspace/current-signature!`; see the component interface." [& args] (apply impl/current-signature! args))

(defn ensure-decl-graph! "Delegates to `kimun.ops.workspace/ensure-decl-graph!`; see the component interface." [& args] (apply impl/ensure-decl-graph! args))

(defn ensure-session! "Delegates to `kimun.ops.workspace/ensure-session!`; see the component interface." [& args] (apply impl/ensure-session! args))

(defn eval-in-session "Delegates to `kimun.ops.workspace/eval-in-session`; see the component interface." [& args] (apply impl/eval-in-session args))

(defn file-stat "Delegates to `kimun.ops.workspace/file-stat`; see the component interface." [& args] (apply impl/file-stat args))

(defn patch-declare-read-cache! "Delegates to `kimun.ops.workspace/patch-declare-read-cache!`; see the component interface." [& args] (apply impl/patch-declare-read-cache! args))

(defn reload-session! "Delegates to `kimun.ops.workspace/reload-session!`; see the component interface." [& args] (apply impl/reload-session! args))

(defn session-key "Delegates to `kimun.ops.workspace/session-key`; see the component interface." [& args] (apply impl/session-key args))

(defn sessions-status "Delegates to `kimun.ops.workspace/sessions-status`; see the component interface." [& args] (apply impl/sessions-status args))

(defn sparql "Delegates to `kimun.ops.workspace/sparql`; see the component interface." [& args] (apply impl/sparql args))

(defn summary "Delegates to `kimun.ops.workspace/summary`; see the component interface." [& args] (apply impl/summary args))

(defn sync-after-command! "Delegates to `kimun.ops.workspace/sync-after-command!`; see the component interface." [& args] (apply impl/sync-after-command! args))

(defn sync-sessions-after-add! "Delegates to `kimun.ops.workspace/sync-sessions-after-add!`; see the component interface." [& args] (apply impl/sync-sessions-after-add! args))
