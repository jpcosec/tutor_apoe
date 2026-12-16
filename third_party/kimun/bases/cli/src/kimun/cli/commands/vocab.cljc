(ns kimun.cli.commands.vocab
  "The `kimun vocab` command group: `compile` (Turtle / RDF-XML source ->
   deterministic `vocab.<p>` Clojure context) and `check` (sha256 freshness +
   roundtrip isomorphism against source with categorized losses)."
  (:require [clojure.string :as str]
            [kimun.out.interface.out :as out]
            [kimun.ops.interface.vocab :as ops-vocab]))

(defn compile-cmd
  "`vocab compile SOURCE --prefix P [--iri I] [--out F]`: see `kimun.ops.vocab/compile!`."
  [args opts ctx]
  (out/ok "vocab compile" {:data (ops-vocab/compile! args opts ctx)}))

(defn check-cmd
  "`vocab check [PREFIX]`: see `kimun.ops.vocab/check-all`. A stale compiled vocabulary is
   `:vocab/stale` (2); a roundtrip mismatch is `:vocab/roundtrip-mismatch` (3)."
  [args opts ctx]
  (let [{:keys [results stale mismatches]} (ops-vocab/check-all args opts ctx)]
    (cond
      (seq stale)
      (out/failure :vocab/stale
                   (str "stale compiled vocabularies: " (str/join ", " (map :prefix stale)))
                   {:stale (mapv :prefix stale) :results results}
                   2)

      (seq mismatches)
      (out/failure :vocab/roundtrip-mismatch
                   (str "roundtrip isomorphism mismatch in: " (str/join ", " (map :prefix mismatches)))
                   {:mismatches (mapv :prefix mismatches) :results results}
                   3)

      :else
      (out/ok "vocab check"
              {:data {:checked (count results)
                      :stale 0
                      :mismatches 0
                      :results results}}))))

(def spec
  "Options of the `vocab` command group."
  {:prefix     {:ref "PREFIX" :desc "Prefix name for vocab.<prefix> (vocab compile)"}
   :iri        {:ref "IRI" :desc "Namespace IRI of the vocabulary (vocab compile)"}
   :out        {:ref "FILE" :desc "Output Clojure path (default resources/kimun/vocab/<prefix>.clj)"}
   :author     {:ref "NAME" :desc "Vocabulary author recorded as :by metadata"}
   :url        {:ref "URL" :desc "Canonical source URL recorded in :origin"}
   :rdf-format {:ref "RDF" :desc "Input RDF format override: turtle | xml"}})

(def commands
  "Subcommand name -> command fn `(fn [args opts ctx] envelope)`."
  {"compile" compile-cmd
   "check" check-cmd})

(defn dispatch
  "Runs subcommand `sub` of `vocab` (`compile` or `check`)."
  [sub args opts ctx]
  (if-let [f (get commands sub)]
    (f (vec args) opts ctx)
    (out/failure :cli/usage
                 (str (if sub (str "unknown subcommand `vocab " sub "`") "missing subcommand for `vocab`")
                      "; expected one of: " (str/join ", " (sort (keys commands))))
                 {:group "vocab" :subcommand sub :known (vec (sort (keys commands)))}
                 6)))
