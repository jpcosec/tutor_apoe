(ns kimun.ports.datalevin
  "Ring 1 host adapter for the Datalevin Babashka pod (`huahaiy/datalevin`):
   discovers a bundled/cached `dtlv` executable offline (never spawning the pod
   at namespace load time), opens durable LMDB connections with a schema it
   receives already translated, and executes transactions, Datalog queries, and `pull` lookups."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kimun.base.interface.err :as err]
            #?(:clj [babashka.pods :as pods])))

(def pod-version
  "Default version of the `huahaiy/datalevin` Babashka pod."
  "1.2.11")

(def pod-coord
  "Pod registry coordinate for Datalevin."
  'huahaiy/datalevin)

(def ^:private exe-name
  "Platform executable name of the Datalevin pod binary."
  (if (str/includes? (str/lower-case (str (System/getProperty "os.name"))) "windows")
    "dtlv.exe"
    "dtlv"))

(def ^:private loaded-vars
  "Atom caching `ns-publics` of `pod.huahaiy.datalevin` so calls work even inside
   sandboxed `sci` evaluation contexts."
  (atom nil))

(defn- bb-executable
  "Path of the running Babashka binary, or nil."
  []
  (or #?(:clj (try (let [cmd (slurp "/proc/self/cmdline")
                         s (subs cmd 0 (max 0 (str/index-of cmd "\u0000")))]
                     (when-not (str/blank? s) s))
                   (catch Exception _ nil))
         :cljs nil)
      (some-> (fs/which "bb") str)))

(defn- cached-pod-files
  "The cached `dtlv` of `pod-version` under `~/.babashka/pods/repository/huahaiy/datalevin`,
   and no other version. It used to fall back to any cached version: a machine with only
   1.1.0 ran that, whose KV deletes of overflow-page values in prefix-compressed DBIs
   corrupt the store (fixed in 1.2.0, datalevin#390; the repo's store broke four times
   on 2026-12-09/10). A missing pinned version is downloaded (`ensure-pod!`)."
  []
  (let [home (System/getProperty "user.home")
        dir (when-not (str/blank? home)
              (fs/path home ".babashka" "pods" "repository" "huahaiy" "datalevin" pod-version))]
    (when (and dir (fs/directory? dir))
      (distinct (map str (filter fs/regular-file? (fs/glob dir (str "**/" exe-name))))))))

(defn- candidates
  "Discovery order for `dtlv`: `$KIMUN_DATALEVIN_POD`, bundled `<bb>/../lib/`,
   then cached `~/.babashka/pods` binaries."
  []
  (let [env (System/getenv "KIMUN_DATALEVIN_POD")
        bb (bb-executable)]
    (concat
     (when-not (str/blank? env) [env])
     (when bb [(str (fs/path (fs/parent bb) ".." "lib" exe-name))])
     (cached-pod-files))))

(defn pod-file
  "Existing path to the Datalevin `dtlv` pod executable, or nil when absent."
  []
  (first (filter #(and % (fs/regular-file? %)) (candidates))))

(defn- resolve-pod-vars!
  "Loads the Datalevin pod via local `pod-file` (or registry download when
   `download?` is true) and caches `ns-publics` of `pod.huahaiy.datalevin`."
  [download?]
  (or @loaded-vars
      #?(:clj
         (if (find-ns 'pod.huahaiy.datalevin)
           (reset! loaded-vars (ns-publics 'pod.huahaiy.datalevin))
           (let [local (pod-file)]
             (cond
               local
               (do (pods/load-pod local)
                   (require 'pod.huahaiy.datalevin)
                   (reset! loaded-vars (ns-publics 'pod.huahaiy.datalevin)))

               download?
               (do (pods/load-pod pod-coord pod-version)
                   (require 'pod.huahaiy.datalevin)
                   (reset! loaded-vars (ns-publics 'pod.huahaiy.datalevin)))

               :else nil)))
         :cljs nil)))

(defn available?
  "True when a local/cached Datalevin pod binary is discoverable and loads
   without network access."
  []
  (try
    (boolean (resolve-pod-vars! false))
    (catch #?(:clj Throwable :cljs :default) _
      false)))

(defn ensure-pod!
  "Ensures the Datalevin pod is loaded and returns its cached public vars map.
   Downloads `pod-version` from the pod registry when no local binary of that version
   is present (pass `{:download? false}` to raise `:datalevin/unavailable` instead)."
  ([] (ensure-pod! {}))
  ([{:keys [download?] :or {download? true}}]
   (or (resolve-pod-vars! (boolean download?))
       (err/raise :datalevin/unavailable
                  "Datalevin pod binary not found locally (set KIMUN_DATALEVIN_POD or install huahaiy/datalevin)"
                  {:version pod-version
                   :checked-candidates (vec (candidates))}))))

(defn- pod-var
  "Resolves function `sym` from cached `pod.huahaiy.datalevin` public vars."
  [sym opts]
  (let [vars (ensure-pod! opts)]
    (or (get vars sym)
        (err/raise :datalevin/missing-fn
                   (str "Datalevin pod does not expose `" sym "`")
                   {:var sym}))))

(defn- call
  "Invokes function `sym` in `pod.huahaiy.datalevin` with `args`."
  [sym args & [opts]]
  (apply (pod-var sym opts) args))

;; Datalevin has no in-memory store: `(create-conn nil …)` creates an LMDB store
;; in a fresh `java.io.tmpdir/datalevin-<uuid>` that nothing deletes, so every
;; ephemeral session left one behind (a full disk on 2026-12-07). kimun owns its
;; ephemeral stores instead: one directory per connection under `ephemeral-root`,
;; named with the owning process id, deleted by `close-conn`; the ones a process
;; left when it died without closing (killed by memcap, a timeout) are swept on
;; the next ephemeral open.

(defn ephemeral-root
  "Directory holding kimun's ephemeral Datalevin stores (`$TMPDIR/kimun-datalevin`)."
  []
  (str (fs/path (System/getProperty "java.io.tmpdir") "kimun-datalevin")))

(defonce ^:private ephemeral-dirs (atom {}))

(defn- pid-alive? [pid]
  (try (.isPresent (java.lang.ProcessHandle/of (long pid))) (catch Exception _ true)))

(defn- sweep-orphans!
  "Deletes the ephemeral stores whose owning process no longer exists."
  []
  (let [root (ephemeral-root)]
    (when (fs/directory? root)
      (doseq [d (fs/list-dir root)
              :let [[_ pid] (re-find #"^(\d+)-" (str (fs/file-name d)))]
              :when (and pid (not (pid-alive? (parse-long pid))))]
        (fs/delete-tree d)))))

(defn- new-ephemeral-dir []
  (sweep-orphans!)
  (let [root (ephemeral-root)]
    (fs/create-dirs root)
    (str (fs/create-temp-dir {:dir root
                              :prefix (str (.pid (java.lang.ProcessHandle/current)) "-")}))))

(defn open-conn
  "Opens (or creates) a Datalevin connection with the already-translated Datomic
   `schema` map (the caller builds it, e.g. from `kimun.kernel.query.datalog/kimun-schema`).
   When `dir` is given, opens a durable LMDB store at `dir` (`get-conn`). When
   `dir` is nil/blank, opens an ephemeral store in a directory kimun owns under
   `ephemeral-root`, which `close-conn` deletes."
  ([schema] (open-conn nil schema {}))
  ([dir schema] (open-conn dir schema {}))
  ([dir schema opts]
   (if (and dir (not (str/blank? (str dir))))
     (do (fs/create-dirs dir)
         (call 'get-conn [(str dir) schema] opts))
     (let [d (new-ephemeral-dir)
           conn (call 'get-conn [d schema] opts)]
       (swap! ephemeral-dirs assoc conn d)
       conn))))

(defn close-conn
  "Closes Datalevin connection `conn` when non-nil and still open; an ephemeral
   one (opened without `dir`) also has its store directory deleted."
  [conn]
  (when (and conn (available?))
    (when-not (call 'closed? [conn])
      (call 'close [conn]))
    (when-let [d (get @ephemeral-dirs conn)]
      (swap! ephemeral-dirs dissoc conn)
      (fs/delete-tree d))))

(defn db-of
  "Returns a point-in-time Datalevin DB value when passed a connection, or `x`
   unchanged if `x` is already a DB value (Datalevin pod `q` returns empty set on
   a raw conn instead of throwing)."
  [conn-or-db]
  (if (call 'conn? [conn-or-db])
    (call 'db [conn-or-db])
    conn-or-db))

(defn transact!
  "Transacts Datomic/Datalevin `tx-data` into `conn`."
  [conn tx-data]
  (when (seq tx-data)
    (call 'transact! [conn (vec tx-data)])))

(defn q
  "Runs a Datomic Datalog query `query` against Datalevin `conn-or-db` (unwrapping
   connections via `db-of`) and optional `:in` `inputs`."
  [query conn-or-db & inputs]
  (apply (pod-var 'q {}) query (db-of conn-or-db) inputs))

(defn pull
  "Runs Datalevin `pull` on `eid` (entity ID or lookup ref) against `conn-or-db`."
  [conn-or-db pattern eid]
  (call 'pull [(db-of conn-or-db) pattern eid]))

(defn schema
  "Returns the active schema map of Datalevin `conn`."
  [conn]
  (call 'schema [conn]))

(defn update-schema!
  "Merges additional attribute definitions `schema-map` into live Datalevin `conn`."
  [conn schema-map]
  (if (seq schema-map)
    (call 'update-schema [conn schema-map])
    (schema conn)))

(defn datalog-kv
  "Returns the underlying LMDB KV store handle for Datalevin connection `conn`."
  [conn]
  (call 'datalog-kv [conn]))

(defn open-dbi!
  "Opens (or creates) named LMDB sub-database `dbi-name` on KV handle `kv`."
  [kv dbi-name]
  (call 'open-dbi [kv (str dbi-name)]))

(defn transact-kv!
  "Atomically applies KV write/delete ops `[:put dbi k v]` / `[:del dbi k]` on `kv`."
  [kv ops]
  (when (seq ops)
    (call 'transact-kv [kv (vec ops)])))

(defn get-kv
  "Reads stored value for key `k` from `dbi-name` on KV handle `kv`, or nil."
  [kv dbi-name k]
  (call 'get-value [kv (str dbi-name) k]))

(defn get-kv-range
  "Reads all `[k v]` pairs from `dbi-name` on KV handle `kv`."
  [kv dbi-name]
  (call 'get-range [kv (str dbi-name) [:all]]))

(defn clear-dbi!
  "Clears all entries in `dbi-name` on KV handle `kv`."
  [kv dbi-name]
  (call 'clear-dbi [kv (str dbi-name)]))
