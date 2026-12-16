(ns legos.kit.core
  "Utilidades compartidas por los legos de archivos y conocimiento: lectura de
   entradas (llegan con clave string desde drivers JSON y keyword desde
   sexpr), fallas tipadas, hash de lectura (`leer antes de escribir`),
   desbordes con presupuesto y el envoltorio `tool-piece`. No es un lego:
   los legos dependen de el por su `interface`."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [legos.output.interface :as output]
            [legos.world.interface :as world]))

(defn fail!
  "Throws an ex-info of `type` (a keyword) with `msg` and `data`."
  [type msg data]
  (throw (ex-info msg (assoc data :type type))))

(defn getk
  "Value of `k` (string) in `m`, also under the keyword key."
  [m k]
  (when (map? m) (let [v (get m k)] (if (some? v) v (get m (keyword k))))))

(defn session?
  "True when `ctx :world` is a live Kimun session."
  [ctx]
  (let [w (:world ctx)] (boolean (and w (map? w) (:state w)))))

(defn sha256
  "Hex sha256 of a byte array."
  [^bytes bs]
  (apply str (map #(format "%02x" %) (.digest (java.security.MessageDigest/getInstance "SHA-256") bs))))

(defn file-hash
  "Hex sha256 of the bytes of `abs`."
  [abs]
  (sha256 (fs/read-all-bytes abs)))

(defn num-input
  "Integer input `k` of `inputs` (number or digit string), else `default`."
  [inputs k default]
  (let [v (getk inputs k)]
    (cond (number? v) (long v)
          (and (string? v) (re-matches #"\d+" v)) (Long/parseLong v)
          :else default)))

(defonce ^:private out-counter (atom 0))

(defn overflow
  "Applies the output budget of `legos.output` to `text`; the overflow file id is derived from the execution id of `ctx`."
  [ctx text opts]
  (output/overflow! text (merge {:id (str (or (:execution-id ctx) "run-adhoc") "-" (swap! out-counter inc))} opts)))

(defn require-read!
  "Existing files must have been read this turn and not changed since
   (`ctx :read-hashes`: abs path -> hash of the last read). `rp` is the
   resolved path of `legos.world` (`resolve-path`)."
  [ctx rp]
  (let [abs (:abs rp)]
    (when (fs/regular-file? abs)
      (let [h (get (some-> (:read-hashes ctx) deref) abs)]
        (cond
          (nil? h) (fail! :legos.fs/read-first
                          (str abs " exists: read it first with fs.read before changing it")
                          {:path abs})
          (not= h (file-hash abs)) (fail! :legos.fs/changed-since-read
                                          (str "file changed since you read it, read again: " abs) {:path abs}))))))

(defn remember!
  "Records the current hash of `abs` as the one just read (or forgets it when the file is gone)."
  [ctx abs]
  (when-let [h (:read-hashes ctx)]
    (if (fs/regular-file? abs) (swap! h assoc abs (file-hash abs)) (swap! h dissoc abs))))

;; --- escrituras: todas pasan por Kimun (K1) -------------------------------------

(defonce ^:private locks (atom {}))

(defn with-file-lock
  "Runs `(f)` holding the mutation queue of the canonical path `abs`:
   concurrent writers of one file (parallel forks) read-modify-write one at a time."
  [abs f]
  (let [k (str (fs/normalize (fs/absolutize abs)))
        lock (or (get @locks k)
                 (get (swap! locks (fn [m] (if (contains? m k) m (assoc m k (Object.))))) k))]
    (locking lock (f))))

(defn write-opts
  "The provenance Kimun records with a write of piece `piece`: `:group` is the
   execution id of `ctx`, `:actor` the piece and `:reason` why."
  [ctx piece reason]
  (cond-> {:group (or (:execution-id ctx) "run-adhoc") :actor piece}
    reason (assoc :reason reason)))

(defn note-activity!
  "Annotates `activity` (the `:activity` of a Kimun write answer) in the turn's
   `:activity-sink`; nil (nothing changed) is not annotated. Returns `activity`."
  [ctx activity]
  (when (and activity (:activity-sink ctx)) (swap! (:activity-sink ctx) conj activity))
  activity)

(defn- world-of [ctx]
  (or (:world ctx)
      (fail! :legos.fs/no-world "writes go through a Kimun session and the context has no :world" {})))

(defn write-file!
  "Writes `content` at `path` (relative, absolute or `~`) through Kimun's
   activity funnel with `:group` = execution id, `:actor` = `piece`. Returns
   `{:path :abs :bytes :activity :content-hash}`; when Kimun rejects the write
   it raises and nothing is written or annotated."
  [ctx piece reason path content]
  (let [rp (world/resolve-path ctx path)
        r (world/write-file! (world-of ctx) (if (:inside? rp) (:rel rp) (:abs rp)) content
                             (write-opts ctx piece reason))]
    {:path (or (:path r) (if (:inside? rp) (:rel rp) (:abs rp))) :abs (:abs rp)
     :bytes (alength (.getBytes ^String content "UTF-8"))
     :activity (note-activity! ctx (:activity r)) :content-hash (:content-hash r)}))

(defn edit-file!
  "Edits the file at `path` through Kimun's `edit-file!` (K3, via the activity
   funnel; see `write-file!` for the provenance). `edits` is
   `[{:old :new :replace-all?}]`; `expected-hash` is the hash of the content the
   caller read. Returns `{:path :abs :matchers :replacements :diff :activity
   :content-hash}`; when Kimun rejects the edit it raises (`:edit/missing`,
   `:edit/ambiguous`, `:edit/overlap`, `:edit/span-too-large`, `:edit/invalid`,
   `:authoring/conflict`) and nothing is written."
  [ctx piece reason path edits expected-hash]
  (let [rp (world/resolve-path ctx path)
        r (world/edit-file! (world-of ctx) (if (:inside? rp) (:rel rp) (:abs rp)) edits
                            (assoc (write-opts ctx piece reason) :expected-hash expected-hash))]
    {:path (or (:path r) (if (:inside? rp) (:rel rp) (:abs rp))) :abs (:abs rp)
     :matchers (:matchers r) :replacements (:replacements r) :diff (:diff r)
     :activity (note-activity! ctx (:activity r)) :content-hash (:content-hash r)}))

(defn assert-knowledge!
  "Persists the proposition `{:r :a :b}` (`:a` a term name) as a declaration of
   `context` through Kimun's `assert!` (K5, via the activity funnel; see
   `write-file!` for the provenance). Returns the Kimun answer (`:id`,
   `:proposition`, `:activity`); the activity is annotated in the turn."
  [ctx piece reason {:keys [r a b]} context]
  (let [res (world/assert! (world-of ctx) {:r r :a (symbol (str a)) :b b}
                           (assoc (write-opts ctx piece reason) :context context))]
    (note-activity! ctx (:activity res))
    res))

(defn delete-file!
  "Deletes the file at `path` through Kimun's activity funnel (see `write-file!`).
   A missing file raises `:legos.fs/not-found`."
  [ctx piece reason path]
  (let [rp (world/resolve-path ctx path)]
    (when-not (fs/regular-file? (:abs rp))
      (fail! :legos.fs/not-found (str "no such file: " path) {:path (str path)}))
    (let [r (world/delete-file! (world-of ctx) (if (:inside? rp) (:rel rp) (:abs rp)) (write-opts ctx piece reason))]
      {:path (if (:inside? rp) (:rel rp) (:abs rp)) :abs (:abs rp)
       :activity (note-activity! ctx (:activity r))})))

(defn tool-piece
  "Wraps a callable tool function `f` (`inputs -> outputs map`) as a registry
   entry. Optional `:inputs`/`:outputs` port metadata (`[{:name :type}]`)."
  ([id capability f] (tool-piece id capability f {}))
  ([id capability f {:keys [inputs outputs]}]
   {:id id
    :promises #{capability}
    :inputs (vec (or inputs []))
    :outputs (vec (or outputs []))
    :execute (fn [_ctx inputs] (f inputs))}))

(defn with-tmp-project
  "Test support: builds a git-initialised temp project (the declarations of
   `kimun/`, `revisions.lock` and the given `files` map of relative path ->
   content), opens a Kimun world over it and calls `(f dir ctx)` with a fresh
   execution context; the project is deleted afterwards."
  [files f]
  (let [dir (str (fs/create-temp-dir {:prefix "legos-lego-"}))]
    (process/shell {:out :string :err :string :dir dir} "git" "init" "-q")
    ;; Kimun keeps its own state (locks) under .kimun/, never part of the project's tree
    (spit (str (fs/path dir ".git" "info" "exclude")) ".kimun/\n" :append true)
    ;; writes outside the project are only allowed under declared external roots (K1)
    (spit (str (fs/path dir "kimun.include.edn"))
          (pr-str {:include/version 1 :models [] :documents []
                   :include/external-roots [(System/getProperty "java.io.tmpdir")]}))
    (fs/copy-tree "kimun" (str (fs/path dir "kimun")))
    (fs/copy "revisions.lock" (str (fs/path dir "revisions.lock")))
    (doseq [[rel content] files]
      (fs/create-dirs (fs/parent (fs/path dir rel)))
      (spit (str (fs/path dir rel)) content))
    (let [w (world/open-world dir)
          ctx {:world w :activity-sink (atom []) :execution-id "run-fs" :read-hashes (atom {})}]
      (try (f dir ctx) (finally (world/close-world w) (fs/delete-tree dir))))))
