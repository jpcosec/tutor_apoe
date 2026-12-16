(ns kimun.pkg.manifest
  "Schema, SHA-256 helpers, and pure validation for Kimun package manifests
   (`pkg.edn`), implementing the per-ring package contract in
   `docs/v2/drafts/diseno-anillos-templates-y-paquetes.md` §3."
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [kimun.base.interface.err :as err]))

(def valid-rings
  "Set of package rings admitted in `pkg.edn` (Ring 0 kernel is closed)."
  #{1 2 3 4})

(def ring-allowed-provides
  "Map from ring number (1-4) to the set of `:provides` capability keys
   permitted in that ring."
  {1 #{:ontologies :shapes :hooks}
   2 #{:engines :indexes}
   3 #{:projections :languages :models :views :hooks}
   4 #{:faces :commands :migrators}})

(def ^:private prefix-pattern
  "Allowed lexical prefix format (`[a-z][a-z0-9-]*`)."
  #"^[a-z][a-z0-9-]*$")

(def ^:private iri-pattern
  "Strict absolute IRI check matching `kimun.kernel.graph.literal`."
  #"^[A-Za-z][A-Za-z0-9+.-]*:[^\s]+$")

(def ^:private sha256-pattern
  "64 lowercase hex characters."
  #"^[0-9a-f]{64}$")

(defn sha256-bytes
  "Lowercase hex SHA-256 digest of byte array `bs`."
  [bs]
  (let [md (java.security.MessageDigest/getInstance "SHA-256")
        digest (.digest md bs)]
    (apply str (map #(format "%02x" (bit-and % 0xff)) digest))))

(defn sha256-str
  "Lowercase hex SHA-256 digest of UTF-8 string `s`."
  [s]
  (sha256-bytes (.getBytes (str s) "UTF-8")))

(defn sha256-file
  "Lowercase hex SHA-256 digest of the file at `path`."
  [path]
  (sha256-bytes
   (java.nio.file.Files/readAllBytes
    (java.nio.file.Paths/get (str path) (make-array String 0)))))

(defn read-manifest
  "Safely reads a `pkg.edn` string `source-str`. Returns `{:ok map}` or
   `{:error {:code :pkg/invalid-manifest :message ...}}`."
  [source-str]
  (let [parsed (err/rescue-any (fn [ex] {::parse-error (or (.getMessage ex) (str ex))})
                               (edn/read-string (str source-str)))]
    (cond
      (::parse-error parsed)
      {:error {:code :pkg/invalid-manifest
               :message (str "failed to parse pkg.edn: " (::parse-error parsed))}}

      (not (map? parsed))
      {:error {:code :pkg/invalid-manifest
               :message (str "pkg.edn must be a map, got " (pr-str parsed))}}

      :else {:ok parsed})))

(defn- non-blank-str?
  "True when `s` is a non-blank string."
  [s]
  (and (string? s) (not (str/blank? s))))

(defn- valid-regex-str?
  "True when `s` is a non-blank string that compiles cleanly as a regex."
  [s]
  (and (non-blank-str? s)
       (try (re-pattern s) true (catch Exception _ false))))

(defn- validate-governance
  "Validates optional `:governance` map inside `pkg.edn`, returning findings."
  [acc pkg gov]
  (cond
    (nil? gov) acc
    (not (map? gov))
    (conj acc {:code :pkg/invalid-governance :pkg pkg
               :message (str "`:governance` must be a map, got " (pr-str gov))})
    :else
    (let [lint (:lint gov)
          lean (:lean gov)
          a1 (cond
               (nil? lint) acc
               (not (map? lint))
               (conj acc {:code :pkg/invalid-governance :pkg pkg
                          :message (str "`:governance :lint` must be a map, got " (pr-str lint))})
               :else
               (cond-> acc
                 (and (contains? lint :rings?) (not (boolean? (:rings? lint))))
                 (conj {:code :pkg/invalid-governance :pkg pkg
                        :message "`:governance :lint :rings?` must be a boolean"})
                 (and (contains? lint :docstrings?) (not (boolean? (:docstrings? lint))))
                 (conj {:code :pkg/invalid-governance :pkg pkg
                        :message "`:governance :lint :docstrings?` must be a boolean"})
                 (and (contains? lint :forbid-patterns)
                      (or (not (sequential? (:forbid-patterns lint)))
                          (not (every? valid-regex-str? (:forbid-patterns lint)))))
                 (conj {:code :pkg/invalid-governance :pkg pkg
                        :message "`:governance :lint :forbid-patterns` must be a vector of valid regex strings"})
                 (and (contains? lint :scan-paths)
                      (or (not (sequential? (:scan-paths lint)))
                          (not (every? non-blank-str? (:scan-paths lint)))))
                 (conj {:code :pkg/invalid-governance :pkg pkg
                        :message "`:governance :lint :scan-paths` must be a vector of non-blank relative paths"})))
          a2 (cond
               (nil? lean) a1
               (not (map? lean))
               (conj a1 {:code :pkg/invalid-governance :pkg pkg
                         :message (str "`:governance :lean` must be a map, got " (pr-str lean))})
               (and (contains? lean :required?) (not (boolean? (:required? lean))))
               (conj a1 {:code :pkg/invalid-governance :pkg pkg
                         :message "`:governance :lean :required?` must be a boolean"})
               (true? (:required? lean))
               (cond-> a1
                 (not (non-blank-str? (:project lean)))
                 (conj {:code :pkg/invalid-governance :pkg pkg
                        :message "`:governance :lean` with `:required? true` requires non-blank `:project`"})
                 (or (not (sequential? (:modules lean)))
                     (empty? (:modules lean))
                     (not (every? #(and (non-blank-str? %) (str/ends-with? % ".lean")) (:modules lean))))
                 (conj {:code :pkg/invalid-governance :pkg pkg
                        :message "`:governance :lean` with `:required? true` requires non-empty `:modules` ending in `.lean`"}))
               :else a1)]
      a2)))

(defn- iri-valid?
  "True when `s` is an absolute IRI string."
  [s]
  (and (string? s)
       (not (str/starts-with? s "xsd:"))
       (boolean (re-matches iri-pattern s))))

(defn- add-finding
  "Appends finding map `{:code :pkg :message}` (with optional `extra`) to `acc`."
  ([acc code pkg msg]
   (conj acc {:code code :pkg pkg :message msg}))
  ([acc code pkg msg extra]
   (conj acc (merge {:code code :pkg pkg :message msg} extra))))

(defn validate-manifest
  "Validates parsed `pkg.edn` map `m` against the per-ring package rules.
   Returns a vector of finding maps `{:code :pkg/... :pkg id :message ...}`."
  [m]
  (if-not (map? m)
    [{:code :pkg/invalid-manifest :pkg nil :message (str "manifest must be a map, got " (pr-str m))}]
    (let [pkg (:id m)
          ring (:ring m)
          f0 []
          f1 (if (and (symbol? pkg) (some? (namespace pkg)) (not (str/blank? (name pkg))))
               f0
               (add-finding f0 :pkg/invalid-id pkg
                            (str "`:id` must be a qualified symbol (`pkg/name`), got " (pr-str pkg))))
          f2 (cond
               (= 0 ring)
               (add-finding f1 :pkg/ring-zero-closed pkg
                            "Ring 0 (canonical kernel) is closed to packages")
               (not (contains? valid-rings ring))
               (add-finding f1 :pkg/invalid-ring pkg
                            (str "`:ring` must be 1, 2, 3, or 4; got " (pr-str ring)))
               :else f1)
          f3 (if (non-blank-str? (:version m))
               f2
               (add-finding f2 :pkg/invalid-version pkg
                            (str "`:version` must be a non-blank string, got " (pr-str (:version m)))))
          pfx (:default-prefix m)
          f4 (cond
               (and (= 1 ring) (nil? pfx))
               (add-finding f3 :pkg/invalid-prefix pkg
                            "Ring 1 package requires `:default-prefix`")
               (and (some? pfx) (not (and (string? pfx) (re-matches prefix-pattern pfx))))
               (add-finding f3 :pkg/invalid-prefix pkg
                            (str "`:default-prefix` must match ^[a-z][a-z0-9-]*$, got " (pr-str pfx)))
               :else f3)
          iri (:iri m)
          f5 (cond
               (and (= 1 ring) (nil? iri))
               (add-finding f4 :pkg/invalid-iri pkg
                            "Ring 1 package requires `:iri`")
               (and (some? iri) (not (iri-valid? iri)))
               (add-finding f4 :pkg/invalid-iri pkg
                            (str "`:iri` must be a valid absolute IRI string, got " (pr-str iri)))
               :else f4)
          reqs (if (contains? m :requires) (:requires m) {})
          f6 (if-not (map? reqs)
               (add-finding f5 :pkg/invalid-requires pkg
                            (str "`:requires` must be a map of {pkg/id version}, got " (pr-str reqs)))
               (reduce (fn [acc [dep ver]]
                         (cond
                           (not (and (symbol? dep) (some? (namespace dep))))
                           (add-finding acc :pkg/invalid-requires pkg
                                        (str "dependency key in `:requires` must be a qualified symbol, got " (pr-str dep)))
                           (not (non-blank-str? ver))
                           (add-finding acc :pkg/invalid-requires pkg
                                        (str "dependency version for " dep " must be a non-blank string, got " (pr-str ver)))
                           :else acc))
                       f5 reqs))
          prov (if (contains? m :provides) (:provides m) {})
          allowed (get ring-allowed-provides ring #{})
          f7 (if-not (map? prov)
               (add-finding f6 :pkg/disallowed-capability pkg
                            (str "`:provides` must be a map, got " (pr-str prov)))
               (reduce (fn [acc [cap items]]
                         (let [non-empty? (or (and (sequential? items) (seq items))
                                              (and (not (sequential? items)) (some? items)))]
                           (cond
                             (not (or (nil? items) (sequential? items)))
                             (add-finding acc :pkg/disallowed-capability pkg
                                          (str "`:provides` " cap " must be a sequential collection")
                                          {:capability cap})
                             (and non-empty? (contains? valid-rings ring) (not (contains? allowed cap)))
                             (add-finding acc :pkg/disallowed-capability pkg
                                          (str "capability " cap " is not permitted in Ring " ring
                                               " (allowed: " (str/join ", " (sort (map name allowed))) ")")
                                          {:capability cap :ring ring})
                             (and (sequential? items)
                                  (not (every? #(or (symbol? %) (string? %)) items)))
                             (add-finding acc :pkg/disallowed-capability pkg
                                          (str "entries in `:provides` " cap " must be symbols or strings")
                                          {:capability cap})
                             :else acc)))
                       f6 prov))
          q? (:quarantine? m)
          f8 (cond
               (and (some? q?) (not (boolean? q?)))
               (add-finding f7 :pkg/invalid-manifest pkg
                            (str "`:quarantine?` must be a boolean, got " (pr-str q?)))
               (and (true? q?) (contains? valid-rings ring) (not= 4 ring))
               (add-finding f7 :pkg/quarantine-outside-ring-4 pkg
                            (str "`:quarantine? true` is only permitted in Ring 4, got Ring " ring)
                            {:ring ring})
               (and (true? q?) (not (non-blank-str? (:retire-when m))))
               (add-finding f7 :pkg/missing-retire-when pkg
                            "package with `:quarantine? true` must declare a non-blank `:retire-when` criterion")
               :else f7)
          f9 (reduce (fn [acc k]
                       (let [h (get m k)]
                         (if (and (some? h) (not (and (string? h) (re-matches sha256-pattern h))))
                           (add-finding acc :pkg/invalid-sha256 pkg
                                        (str k " must be a 64-char lowercase hex SHA-256, got " (pr-str h))
                                        {:field k})
                           acc)))
                     f8 [:sha256 :source-sha256])
          f10 (validate-governance f9 pkg (:governance m))]
      f10)))
