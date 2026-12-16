(ns kimun.declare.reading-cache
  "Disk-backed compressed cache of `(reading ...)` results keyed by
   `[reader-signature path git-blob-sha]` (docs/v2/drafts/diseno-declaraciones.md §6
   & `task-cache-of-readings-by-git-blob-hash`).

   Only clean tracked files matching `HEAD` receive a git blob hash from
   `kimun.kernel.ports.git/blob-hashes`; dirty, staged, or untracked files are
   omitted and always re-read. Storeless projects (no existing `.kimun/`
   directory) remain strictly read-only unless `:write? true` is explicitly
   requested."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [kimun.base.interface.canon :as canon]
            [kimun.ports.interface.default :as default-host]
            [kimun.ports.interface.git :as git]
            [kimun.declare.declare :as declare])
  (:import [java.io BufferedInputStream BufferedOutputStream]
           [java.util.zip GZIPInputStream GZIPOutputStream]))

(def cache-version
  "Format version tag included in every persisted cache payload and reader key."
  "v2")

(def ^:private max-stale-entries
  "Default maximum number of inactive/stale entries retained across flushes."
  256)

(def ^:private std-prop-keys
  "Proposition keys eligible for compact packed `reading-cache` v2 serialization."
  #{:id :r :a :b :context :at :how :by :source})

(defn- clean-path
  "Normalizes relative file path `p` by removing leading `./`."
  [p]
  (str/replace (str p) #"^(\./)+" ""))

(defn- decl-fingerprint
  "Canonical digest over all sorted declaration file contents `{path text}` so any
   change in any `kimun/**/*.clj` invalidates cached readings safely."
  [host decl-sources]
  (let [entries (->> (or decl-sources [])
                     (map (fn [{:keys [file text]}]
                            [(clean-path file) (str text)]))
                     (sort-by first)
                     vec)]
    (canon/digest host {:version cache-version :declarations entries})))

(defn- context-fingerprints
  "Builds `{context-str digest}` where each context's digest covers ONLY the
   declaration files in its own transitive `:requires` closure (sorted by path).
   Returns `{:by-ctx {...} :global digest}`."
  [host decl-sources]
  (let [global (decl-fingerprint host decl-sources)
        headers (try
                  (mapv (fn [{:keys [file text]}]
                          (assoc (declare/header-of text file) :file file :text text))
                        (or decl-sources []))
                  (catch Throwable _ nil))]
    (if-not headers
      {:by-ctx {} :global global}
      (let [by-ctx (into {} (map (fn [h] [(:context h) h])) headers)
            closure (fn [start]
                      (loop [seen #{start}
                             q [start]]
                        (if (empty? q)
                          seen
                          (let [c (peek q)
                                q' (pop q)
                                reqs (remove seen (:requires (get by-ctx c)))]
                            (recur (into seen reqs) (into q' reqs))))))]
        {:global global
         :by-ctx (into {}
                       (for [c (keys by-ctx)
                             :let [deps (keep by-ctx (closure c))]]
                         [c (decl-fingerprint host deps)]))}))))

(defn reader-key
  "Deterministic canonical digest identifying reader `r` together with its
   context's transitive declaration fingerprint `decl-fp-or-map`."
  ([host decl-fp-or-map r]
   (let [fp (if (map? decl-fp-or-map)
              (get-in decl-fp-or-map [:by-ctx (str (:context r))] (:global decl-fp-or-map))
              decl-fp-or-map)]
     (canon/digest host {:version cache-version
                         :decl-fp fp
                         :pattern (:pattern r)
                         :at (:at r)
                         :context (:context r)}))))

(defn- intern-table
  "Helper returning `[idx-fn items-fn]` for building deterministic shared dictionaries."
  []
  (let [idx-m (atom {})
        items (atom [])]
    [(fn [v]
       (if-let [i (get @idx-m v)]
         i
         (let [i (count @items)]
           (swap! items conj v)
           (swap! idx-m assoc v i)
           i)))
     (fn [] @items)]))

(defn- packable-entry?
  "True when `[rkey path sha]` entry's `:emitted` vector uses only standard keys,
   `:source {:path path}`, and canonical `:id`."
  [host [_ path _] entry]
  (and (map? entry)
       (vector? (:emitted entry))
       (= #{:emitted} (set (keys entry)))
       (every? (fn [p]
                 (and (map? p)
                      (every? std-prop-keys (keys p))
                      (= {:path path} (:source p))
                      (= (:id p) (canon/digest host {:r (:r p)
                                                     :a (:a p)
                                                     :b (:b p)
                                                     :context (:context p)}))))
               (:emitted entry))))

(defn pack-entries
  "Packs `{k entry}` into compact dictionary-encoded v2 structure (omitting `:id`
   and `:source` on standard emitted propositions)."
  [host entries]
  (let [[intern-rel rels-fn] (intern-table)
        [intern-ctx ctxs-fn] (intern-table)
        [intern-by  bys-fn]  (intern-table)
        [intern-at  ats-fn]  (intern-table)
        packed (reduce-kv
                (fn [acc k entry]
                  (if-not (packable-entry? host k entry)
                    (assoc acc k {:raw entry})
                    (let [groups (->> (:emitted entry)
                                      (partition-by (juxt :context :by :at :how))
                                      (mapv (fn [grp]
                                              (let [p0 (first grp)
                                                    hdr [(intern-ctx (:context p0))
                                                         (intern-by (:by p0))
                                                         (intern-at (:at p0))
                                                         (:how p0)]
                                                    tuples (mapv (fn [p]
                                                                   [(intern-rel (:r p)) (:a p) (:b p)])
                                                                 grp)]
                                                [hdr tuples]))))]
                      (assoc acc k {:g groups}))))
                {}
                (or entries {}))]
    {:version cache-version
     :dicts {:rels (rels-fn) :ctxs (ctxs-fn) :bys (bys-fn) :ats (ats-fn)}
     :entries packed}))

(defn unpack-entries
  "Unpacks a v2 dictionary-encoded cache payload back to `{k entry}` maps,
   recomputing deterministic proposition `:id` and restoring `:source`."
  [host {:keys [version dicts entries]}]
  (if (not (and (= cache-version version) (map? entries)))
    {}
    (let [{:keys [rels ctxs bys ats]} dicts]
      (reduce-kv
       (fn [acc [_ path _ :as k] v]
         (cond
           (and (map? v) (contains? v :raw))
           (assoc acc k (:raw v))

           (and (map? v) (vector? (:g v)))
           (let [emitted
                 (into []
                       (mapcat (fn [[[ctx-i by-i at-i how] tuples]]
                                 (let [ctx (nth ctxs ctx-i nil)
                                       by  (nth bys by-i nil)
                                       at  (nth ats at-i nil)
                                       src {:path path}]
                                   (map (fn [[r-i a b]]
                                          (let [r (nth rels r-i nil)]
                                            {:r r
                                             :a a
                                             :b b
                                             :context ctx
                                             :at at
                                             :id (canon/digest host {:r r :a a :b b :context ctx})
                                             :how how
                                             :by by
                                             :source src}))
                                        tuples))))
                       (:g v))]
             (assoc acc k {:emitted emitted}))

           :else acc))
       {}
       entries))))

(defn- prune-entries
  "Retains all entries in `touched` or matching current git `hashes`, plus at
   most `max-stale` remaining entries."
  [entries touched hashes max-stale]
  (let [active? (fn [[_ path sha :as k]]
                  (or (contains? touched k)
                      (and (some? sha) (= sha (get hashes path)))))
        active (into {} (filter (fn [[k _]] (active? k))) entries)
        stale (filterv (fn [[k _]] (not (active? k))) entries)
        kept-stale (if (pos? max-stale)
                     (subvec stale (max 0 (- (count stale) (long max-stale))))
                     [])]
    (into active kept-stale)))

(defn load-entries
  "Reads cached `{[rkey path blob-sha] {:emitted [...]}}` entries from gzipped
   EDN `cache-file`, returning `{}` when missing, malformed, or version-mismatched."
  [cache-file]
  (when (fs/regular-file? cache-file)
    (try
      (with-open [in (-> (fs/file cache-file) io/input-stream BufferedInputStream. GZIPInputStream. io/reader java.io.PushbackReader.)]
        (let [data (edn/read {:eof nil} in)]
          (if (map? data)
            (unpack-entries default-host/host data)
            {})))
      (catch Exception _
        {}))))

(defn save-entries!
  "Atomically persists compact packed `{:version :dicts :entries}` as gzipped EDN
   to `cache-file`, removing any superseded `v1.edn.gz` sibling."
  [cache-file entries]
  (let [parent (fs/parent cache-file)]
    (fs/create-dirs parent)
    (let [tmp (fs/path parent (str (fs/file-name cache-file) ".tmp-" (System/nanoTime)))]
      (try
        (with-open [out (-> (fs/file tmp) io/output-stream BufferedOutputStream. GZIPOutputStream. (io/writer :encoding "UTF-8"))]
          (.write out (pr-str (pack-entries default-host/host entries))))
        (try
          (fs/move tmp cache-file {:replace-existing true :atomic-move true})
          (catch Exception _
            (fs/move tmp cache-file {:replace-existing true})))
        (let [legacy-v1 (fs/path parent "v1.edn.gz")]
          (when (and (not= (fs/file-name cache-file) "v1.edn.gz")
                     (fs/regular-file? legacy-v1))
            (try (fs/delete-if-exists legacy-v1) (catch Exception _ nil))))
        (finally
          (when (fs/exists? tmp)
            (fs/delete-if-exists tmp)))))))

(defn open-cache
  "Opens a git-blob-hash (and optional content-hash) reading cache session for
   `root` and `decl-sources` (`[{:file rel :text str} ...]`). Returns
   `{:cache-opt m-or-nil :flush! fn :stats fn}`:
   - `:cache-opt` is suitable to pass directly as `:cache` to `reading/run`, or nil
     when disabled (`KIMUN_NO_READING_CACHE=1` or neither clean git blob hashes nor
     `:content-hash?` is active);
   - `:flush!` prunes stale entries and persists compact v2 entries to
     `<root>/.kimun/reading-cache/v2.edn.gz` only when `(fs/directory? (fs/path root \".kimun\"))`
     already exists (or `:write? true`), `:no-disk-write?` is false, and new misses
     were recorded.
   Options: `:host`, `:blob-hashes`, `:cache-file`, `:write?`, `:no-disk-write?`,
   `:env`, `:mem-cache`, `:content-hash?`, `:max-stale`."
  ([root decl-sources] (open-cache root decl-sources {}))
  ([root decl-sources {:keys [host blob-hashes cache-file write? no-disk-write? env mem-cache content-hash? max-stale]
                       :or {host default-host/host max-stale max-stale-entries}}]
   (let [disabled? (= "1" (or (get env "KIMUN_NO_READING_CACHE")
                              (System/getenv "KIMUN_NO_READING_CACHE")))
         hashes (when-not disabled?
                  (if (some? blob-hashes)
                    blob-hashes
                    (or (git/blob-hashes root [".kimun"]) {})))
         use-content-hash? (boolean (or content-hash? (some? mem-cache)))]
     (if (or disabled? (and (empty? hashes) (not use-content-hash?)))
       {:cache-opt nil
        :flush! (constantly false)
        :stats (constantly {:hits 0 :misses 0 :entries 0 :persisted? false})}
       (let [store-dir (fs/path root ".kimun")
             can-write? (boolean (and (not no-disk-write?)
                                      (or write? (fs/directory? store-dir))))
             target (or cache-file (fs/path store-dir "reading-cache" (str cache-version ".edn.gz")))
             initial (cond
                       (and mem-cache (seq @mem-cache)) @mem-cache
                       :else (let [disk (or (load-entries target) {})]
                               (when (and mem-cache (seq disk))
                                 (reset! mem-cache disk))
                               disk))
             decl-fps (context-fingerprints host decl-sources)
             state (atom {:entries initial :touched #{} :dirty? false :hits 0 :misses 0 :persisted? false})]
         {:cache-opt
          {:blob-hashes (or hashes {})
           :content-hash? use-content-hash?
           :reader-key (partial reader-key host decl-fps)
           :get (fn [k]
                  (let [v (get (:entries @state) k)]
                    (when v
                      (swap! state #(-> % (update :hits inc) (update :touched conj k))))
                    v))
           :put! (fn [k entry]
                   (when mem-cache
                     (swap! mem-cache assoc k entry))
                   (swap! state (fn [s]
                                  (-> s
                                      (assoc-in [:entries k] entry)
                                      (update :touched conj k)
                                      (assoc :dirty? true)
                                      (update :misses inc)))))}
          :flush! (fn []
                    (let [s @state]
                      (if (and can-write? (:dirty? s))
                        (let [pruned (prune-entries (:entries s) (:touched s) (or hashes {}) max-stale)]
                          (when mem-cache
                            (reset! mem-cache pruned))
                          (save-entries! target pruned)
                          (swap! state assoc :entries pruned :dirty? false :persisted? true)
                          true)
                        false)))
          :stats (fn []
                   (let [{:keys [hits misses entries persisted?]} @state]
                     {:hits hits :misses misses :entries (count entries) :persisted? persisted? :can-write? can-write?}))})))))
