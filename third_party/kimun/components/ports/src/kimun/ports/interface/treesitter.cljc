(ns kimun.ports.interface.treesitter
  "Public interface of the `ports` component sub-namespace `treesitter`: delegating wrappers over `kimun.ports.treesitter` for the vars used outside the component; callers require only this namespace."
  (:require [kimun.ports.treesitter :as impl]))

(defn available? "Delegates to `kimun.ports.treesitter/available?`; see the component interface." [& args] (apply impl/available? args))

(defn block-span "Delegates to `kimun.ports.treesitter/block-span`; see the component interface." [& args] (apply impl/block-span args))

(defn blocks "Delegates to `kimun.ports.treesitter/blocks`; see the component interface." [& args] (apply impl/blocks args))

(defn cache-pod-path "Delegates to `kimun.ports.treesitter/cache-pod-path`; see the component interface." [& args] (apply impl/cache-pod-path args))

(defn parse-block "Delegates to `kimun.ports.treesitter/parse-block`; see the component interface." [& args] (apply impl/parse-block args))

(defn install-hint "Delegates to `kimun.ports.treesitter/install-hint`; see the component interface." [& args] (apply impl/install-hint args))

(defn install-pod! "Delegates to `kimun.ports.treesitter/install-pod!`; see the component interface." [& args] (apply impl/install-pod! args))

(def known-platforms "Delegates to `kimun.ports.treesitter/known-platforms`; see the component interface." impl/known-platforms)

(defn kimun-version "Delegates to `kimun.ports.treesitter/kimun-version`; see the component interface." [& args] (apply impl/kimun-version args))

(defn lookup-pod "Delegates to `kimun.ports.treesitter/lookup-pod`; see the component interface." [& args] (apply impl/lookup-pod args))

(defn missing-pod-message "Delegates to `kimun.ports.treesitter/missing-pod-message`; see the component interface." [& args] (apply impl/missing-pod-message args))

(defn parse-lang "Delegates to `kimun.ports.treesitter/parse-lang`; see the component interface." [& args] (apply impl/parse-lang args))

(def parser-version "Delegates to `kimun.ports.treesitter/parser-version`; see the component interface." impl/parser-version)

(defn pod-file "Delegates to `kimun.ports.treesitter/pod-file`; see the component interface." [& args] (apply impl/pod-file args))

(defn pod-platform "Delegates to `kimun.ports.treesitter/pod-platform`; see the component interface." [& args] (apply impl/pod-platform args))

(defn resolved-pod "Delegates to `kimun.ports.treesitter/resolved-pod`; see the component interface." [& args] (apply impl/resolved-pod args))

(defn sha256-file "Delegates to `kimun.ports.treesitter/sha256-file`; see the component interface." [& args] (apply impl/sha256-file args))

(defn source-lines "Delegates to `kimun.ports.treesitter/source-lines`; see the component interface." [& args] (apply impl/source-lines args))

(defn unavailable-data "Delegates to `kimun.ports.treesitter/unavailable-data`; see the component interface." [& args] (apply impl/unavailable-data args))

(defn version "Delegates to `kimun.ports.treesitter/version`; see the component interface." [& args] (apply impl/version args))

(defn with-final-newline "Delegates to `kimun.ports.treesitter/with-final-newline`; see the component interface." [& args] (apply impl/with-final-newline args))
