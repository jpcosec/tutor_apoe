(ns kimun.ops.ingest
  "Read-only ingest of an SLDB v1 store (`.sldb`: `store.yaml` + `core/documents/**`) into
   kimun's document records (docs/v2/12 `RS1`; owner 2026-12-12: kimun reads v1, sldb is not
   touched and not replaced). Nothing here writes: no file is created, moved or deleted, and
   the store is opened for reading only.

   ## What a v1 store is, as this namespace reads it

   `<store>/store.yaml` declares `version`, `links`, `models` (`{:name :model_ref :path}`) and
   the tag/namespace declarations. `<store>/core/documents/<ModelName>/<id>.yaml` is one
   payload per document: the document's fields plus v1's own envelope keys `name`, `path`,
   `source_hash`, `content_hash`, `field_hashes`, `semantic_tags`, `provenance`.

   ## Input set (nothing else is read)

   Every `*.yaml` under `core/documents/**`, one pass, sorted by path. `links` and the
   `include:` globs are **not** resolved against a consumer repository: a payload's `path` and
   `source_hash` are recorded exactly as the v1 store wrote them, and an inferred input like
   `index.sqlite` (derived, when present) is never consulted. The store's own `models:` list is
   the only schema authority.

   ## Emit shape (one shape, for every document)

       {:id     <payload `name`, else the file stem>
        :model  <ModelName, the directory under core/documents/>
        :path   <payload `path` as written, or nil>
        :fields {<field> <value> ...}          ; the document's own fields
        :hashes {:source  <source_hash>
                 :content <content_hash>
                 :fields  {<field> <hash> ...}}}   ; field_hashes as written

   `:fields` carries scalars, vectors of scalars and flat maps of scalars; v1's envelope keys
   are lifted into `:id`/`:path`/`:hashes` rather than repeated as fields. A field of any other
   shape is not emitted (its document still is) and is reported, never silently dropped.

   ## Losses: a closed vocabulary of reasons

   Every dropped document or field is one entry of `:lost`, `{:id :path :reason :detail}`, with
   the document id, and the only reasons are:

   - `:unmappable-model` — the document lives under a model the store's `models:` does not
     declare, so kimun cannot attribute it. A *document* loss; the ingest continues.
   - `:missing-payload` — the file is empty or is not a YAML mapping: there is no payload to
     read. A *document* loss.
   - `:unknown-field` — a payload key that is neither a v1 envelope key nor covered by
     `field_hashes`: the v1 store does not account for it, so kimun will not guess. A *field*
     loss.
   - `:unsupported-field-type` — a field whose value is not a scalar, a vector of scalars or a
     flat map of scalars. A *field* loss.

   A per-document or per-field loss is never an error and never stops the walk (the desk is
   read whole). The one hard error is `:ingest/unreadable-store`: the path is not a directory,
   or `store.yaml` is missing or not a YAML mapping."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.models.interface.payload :as payload]))

(def store-file
  "The store manifest of an SLDB v1 store."
  "store.yaml")

(def documents-dir
  "Where a v1 store keeps its document payloads, one directory per model."
  "core/documents")

(def envelope-keys
  "The keys a v1 payload carries for v1 itself, not for the document: they are lifted into
   `:id`/`:path`/`:hashes` and never emitted as fields."
  #{"name" "path" "source_hash" "content_hash" "field_hashes" "semantic_tags" "provenance"})

(defn- yaml-map
  "`path` as a payload map, or nil when it is empty or not a mapping
   (`kimun.lib.models.payload/read-file`: the ring contract keeps the parse out of `ops`)."
  [path]
  (payload/read-file path))

(defn- store-manifest
  "`<store>/store.yaml` as a map. The only hard error of this namespace: without a readable
   manifest there is no store to read."
  [store]
  (let [dir (fs/path store)
        file (fs/path dir store-file)]
    (when-not (fs/directory? dir)
      (err/raise :ingest/unreadable-store
                 (str "not an SLDB v1 store: " (str dir) " is not a directory")
                 {:store (str dir)}))
    (when-not (fs/exists? file)
      (err/raise :ingest/unreadable-store
                 (str "not an SLDB v1 store: " (str file) " is missing")
                 {:store (str dir) :expected store-file}))
    (or (yaml-map file)
        (err/raise :ingest/unreadable-store
                   (str "cannot read " (str file) ": it is not a YAML mapping")
                   {:store (str dir) :file store-file}))))

(defn models
  "The store's `models:` as `{name {:name :model_ref :path}}`: the only schema authority this
   ingest accepts."
  [manifest]
  (into {}
        (keep (fn [m]
                (when-let [n (some-> m (get "name") str not-empty)]
                  [n {:name n
                      :model_ref (some-> m (get "model_ref") str)
                      :path (some-> m (get "path") str)}])))
        (or (get manifest "models") [])))

(defn document-files
  "Every `*.yaml` under `core/documents/**`, sorted by path: the input set, and nothing else.
   Each entry is `{:file :rel :model :id}`, where `:model` is the directory that names the
   model and `:id` the file stem."
  [store]
  (let [root (fs/path store documents-dir)]
    (if-not (fs/directory? root)
      []
      (->> (fs/glob root "**.yaml")
           (map fs/path)
           (sort-by str)
           (mapv (fn [f]
                   (let [rel (-> (str (fs/relativize (fs/path store) f))
                                 (str/replace "\\" "/"))
                         parts (vec (str/split rel #"/"))]
                     {:file (str f)
                      :rel rel
                      ;; core/documents/<Model>/<file>.yaml
                      :model (when (> (count parts) 3) (nth parts 2))
                      :id (let [n (str (fs/file-name f))] (if (str/ends-with? n ".yaml") (subs n 0 (- (count n) 5)) n))})))))))

(defn supported-value?
  "Whether `v` is a value kimun's document record carries: nil, a scalar, a vector of scalars,
   or a flat map of scalars."
  [v]
  (let [scalar? #(or (nil? %) (string? %) (number? %) (boolean? %) (keyword? %))]
    (cond
      (scalar? v) true
      (vector? v) (every? scalar? v)
      (map? v) (every? (fn [[_ x]] (scalar? x)) v)
      :else false)))

(defn record
  "The emit shape of `payload` for `entry` (see the namespace docstring):
   `{:id :model :path :fields :hashes}`."
  [entry payload]
  (let [hashes (get payload "field_hashes")
        hashed (into #{} (keep (fn [[k _]] (some-> k str))) (when (map? hashes) hashes))]
    {:id (or (some-> payload (get "name") str not-empty) (:id entry))
     :model (:model entry)
     :path (some-> payload (get "path") str)
     :fields (into (sorted-map)
                   (keep (fn [[k v]]
                           (let [k (str k)]
                             (when (and (not (envelope-keys k)) (contains? hashed k)
                                        (supported-value? v))
                               [k v]))))
                   payload)
     :hashes {:source (some-> payload (get "source_hash") str)
              :content (some-> payload (get "content_hash") str)
              :fields (or hashes {})}}))

(defn- field-losses
  "The `:lost` entries a payload contributes: its unaccounted keys and its unsupported values."
  [entry payload]
  (let [hashes (get payload "field_hashes")
        hashed (into #{} (keep (fn [[k _]] (some-> k str))) (when (map? hashes) hashes))
        id (or (some-> payload (get "name") str not-empty) (:id entry))]
    (into []
          (keep (fn [[k v]]
                  (let [k (str k)]
                    (cond
                      (envelope-keys k) nil
                      (not (contains? hashed k))
                      {:id id :path (some-> payload (get "path") str) :reason :unknown-field
                       :detail (str "field `" k "` has no entry in field_hashes, so the v1 store"
                                    " does not account for it")}
                      (not (supported-value? v))
                      {:id id :path (some-> payload (get "path") str) :reason :unsupported-field-type
                       :detail (str "field `" k "` is a " (some-> v type str)
                                    "; kimun carries scalars, vectors of scalars and flat maps")}
                      :else nil))))
          payload)))

(defn ingest-document
  "`{:document record-or-nil :lost [...]}` for one input entry."
  [entry]
  (if-let [payload (yaml-map (:file entry))]
    {:document (record entry payload) :lost (field-losses entry payload)}
    {:document nil
     :lost [{:id (:id entry) :path (:rel entry) :reason :missing-payload
             :detail (str (:rel entry) " is empty or is not a YAML mapping")}]}))

(defn ingest
  "Reads the v1 store at `store` and returns
   `{:documents [...] :lost [...] :summary {...}}`. Read-only: no file under `store` is
   written, moved or deleted. See the namespace docstring for the emit shape and the closed
   vocabulary of loss reasons."
  [store]
  (let [manifest (store-manifest store)
        declared (models manifest)
        files (document-files store)
        results (mapv (fn [entry]
                        (if (contains? declared (:model entry))
                          (ingest-document entry)
                          {:document nil
                           :lost [{:id (:id entry) :path (:rel entry)
                                   :reason :unmappable-model
                                   :detail (str "model `" (:model entry) "` is not declared in "
                                                store-file " models:")}]}))
                      files)
        documents (into [] (keep :document) results)
        lost (into [] (mapcat :lost) results)
        by-reason (frequencies (map :reason lost))]
    {:documents documents
     :lost lost
     :summary {:input (count files)
               :documents (count documents)
               :lost (count lost)
               :lost-documents (count (filter #(#{:unmappable-model :missing-payload} (:reason %)) lost))
               :lost-fields (count (filter #(#{:unknown-field :unsupported-field-type} (:reason %)) lost))
               :by-reason (into (sorted-map) (map (fn [[k v]] [(name k) v])) by-reason)
               :models (count declared)
               :store (str (fs/path store))}}))
