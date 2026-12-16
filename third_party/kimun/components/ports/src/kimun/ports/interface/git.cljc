(ns kimun.ports.interface.git
  "Public interface of the `ports` component sub-namespace `git`: delegating wrappers over `kimun.ports.git` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ports.git :as impl]))

(defn blob-hashes "Delegates to `kimun.ports.git/blob-hashes`; see the component interface." [& args] (apply impl/blob-hashes args))

(defn changed-since "Delegates to `kimun.ports.git/changed-since`; see the component interface." [& args] (apply impl/changed-since args))

(defn ignored-paths "Delegates to `kimun.ports.git/ignored-paths`; see the component interface." [& args] (apply impl/ignored-paths args))

(defn list-files "Delegates to `kimun.ports.git/list-files`; see the component interface." [& args] (apply impl/list-files args))

(defn repo-head "Delegates to `kimun.ports.git/repo-head`; see the component interface." [& args] (apply impl/repo-head args))

(defn repo-root "Delegates to `kimun.ports.git/repo-root`; see the component interface." [& args] (apply impl/repo-root args))

(defn resolve-commit "Delegates to `kimun.ports.git/resolve-commit`; see the component interface." [& args] (apply impl/resolve-commit args))

(defn show "Delegates to `kimun.ports.git/show`; see the component interface." [& args] (apply impl/show args))

(defn user-name "Delegates to `kimun.ports.git/user-name`; see the component interface." [& args] (apply impl/user-name args))
