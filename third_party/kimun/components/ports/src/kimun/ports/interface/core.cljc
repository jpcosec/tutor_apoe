(ns kimun.ports.interface.core
  "Public interface of the `ports` component sub-namespace `core`: delegating wrappers over `kimun.ports.core` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ports.core :as impl]))

(defn algorithm "Delegates to `kimun.ports.core/algorithm`; see the component interface." [& args] (apply impl/algorithm args))

(defn digest-str "Delegates to `kimun.ports.core/digest-str`; see the component interface." [& args] (apply impl/digest-str args))

(defn graphemes "Delegates to `kimun.ports.core/graphemes`; see the component interface." [& args] (apply impl/graphemes args))

(defn hasher "Delegates to `kimun.ports.core/hasher`; see the component interface." [& args] (apply impl/hasher args))

(defn nfc "Delegates to `kimun.ports.core/nfc`; see the component interface." [& args] (apply impl/nfc args))

(defn segmenter "Delegates to `kimun.ports.core/segmenter`; see the component interface." [& args] (apply impl/segmenter args))

(defn text "Delegates to `kimun.ports.core/text`; see the component interface." [& args] (apply impl/text args))
