(ns kimun.ops.interface.plugins
  "Public interface of the `ops` component sub-namespace `plugins`: delegating wrappers over `kimun.ops.plugins` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ops.plugins :as impl]))

(defn dispatch-governed "Delegates to `kimun.ops.plugins/dispatch-governed`; see the component interface." [& args] (apply impl/dispatch-governed args))

(defn dispatch-governed-in-session "Delegates to `kimun.ops.plugins/dispatch-governed-in-session`; see the component interface." [& args] (apply impl/dispatch-governed-in-session args))

(defn eval-command "Delegates to `kimun.ops.plugins/eval-command`; see the component interface." [& args] (apply impl/eval-command args))

(defn governed-mcp-tools "Delegates to `kimun.ops.plugins/governed-mcp-tools`; see the component interface." [& args] (apply impl/governed-mcp-tools args))

(defn has-project-sources? "Delegates to `kimun.ops.plugins/has-project-sources?`; see the component interface." [& args] (apply impl/has-project-sources? args))

(defn open-project-session "Delegates to `kimun.ops.plugins/open-project-session`; see the component interface." [& args] (apply impl/open-project-session args))

(defn plugins-dispatch "Delegates to `kimun.ops.plugins/plugins-dispatch`; see the component interface." [& args] (apply impl/plugins-dispatch args))

(defn project-sources "Delegates to `kimun.ops.plugins/project-sources`; see the component interface." [& args] (apply impl/project-sources args))

(defn project-reader "Delegates to `kimun.ops.plugins/project-reader`; see the component interface." [& args] (apply impl/project-reader args))

(defn project-root "Delegates to `kimun.ops.plugins/project-root`; see the component interface." [& args] (apply impl/project-root args))

(defn repo-files "Delegates to `kimun.ops.plugins/repo-files`; see the component interface." [& args] (apply impl/repo-files args))

(defn safe-data "Delegates to `kimun.ops.plugins/safe-data`; see the component interface." [& args] (apply impl/safe-data args))

(def spec "Delegates to `kimun.ops.plugins/spec`; see the component interface." impl/spec)

(defn session-backend "Delegates to `kimun.ops.plugins/session-backend`; see the component interface." [& args] (apply impl/session-backend args))

(defn types-dispatch "Delegates to `kimun.ops.plugins/types-dispatch`; see the component interface." [& args] (apply impl/types-dispatch args))

(defn view-dispatch "Delegates to `kimun.ops.plugins/view-dispatch`; see the component interface." [& args] (apply impl/view-dispatch args))

(defn with-project-session "Delegates to `kimun.ops.plugins/with-project-session`; see the component interface." [& args] (apply impl/with-project-session args))
