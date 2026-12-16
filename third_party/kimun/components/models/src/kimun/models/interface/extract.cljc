(ns kimun.models.interface.extract
  "Public interface of the `models` component sub-namespace `extract`: delegating wrappers over `kimun.models.extract` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.models.extract :as impl]))

(defn extract "Delegates to `kimun.models.extract/extract`; see the component interface." [& args] (apply impl/extract args))

(defn extract-raw "Delegates to `kimun.models.extract/extract-raw`; see the component interface." [& args] (apply impl/extract-raw args))
