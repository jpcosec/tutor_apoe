(ns kimun.analysis.interface.search
  "Public interface of the `analysis` component sub-namespace `search`: delegating wrappers over `kimun.analysis.search` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.analysis.search :as impl]))

(defn corpus-rank "Delegates to `kimun.analysis.search/corpus-rank`; see the component interface." [& args] (apply impl/corpus-rank args))

(defn repo-text-search "Delegates to `kimun.analysis.search/repo-text-search`; see the component interface." [& args] (apply impl/repo-text-search args))

(defn sections-find "Delegates to `kimun.analysis.search/sections-find`; see the component interface." [& args] (apply impl/sections-find args))
