(ns kimun.analysis.interface.analysis
  "Public interface of the `analysis` component sub-namespace `analysis`: delegating wrappers over `kimun.analysis.analysis` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.analysis.analysis :as impl]))

(defn central "Delegates to `kimun.analysis.analysis/central`; see the component interface." [& args] (apply impl/central args))

(defn components "Delegates to `kimun.analysis.analysis/components`; see the component interface." [& args] (apply impl/components args))

(defn cycles "Delegates to `kimun.analysis.analysis/cycles`; see the component interface." [& args] (apply impl/cycles args))

(defn isolated "Delegates to `kimun.analysis.analysis/isolated`; see the component interface." [& args] (apply impl/isolated args))

(defn layers "Delegates to `kimun.analysis.analysis/layers`; see the component interface." [& args] (apply impl/layers args))

(defn path-between "Delegates to `kimun.analysis.analysis/path-between`; see the component interface." [& args] (apply impl/path-between args))

(defn similar-to "Delegates to `kimun.analysis.analysis/similar-to`; see the component interface." [& args] (apply impl/similar-to args))
