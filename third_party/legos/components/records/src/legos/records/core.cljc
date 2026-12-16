(ns legos.records.core
  "Execution records as EDN files: one file per run under a records directory, named by
   execution id. The loop's event stream is the record content; the web
   layer reads these back for `/api/runs`."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.string :as str]))

(declare save-record!)

(defn new-execution-id
  "A fresh execution id: `run-<uuid8>-<millis>`."
  []
  (str "run-" (subs (str (java.util.UUID/randomUUID)) 0 8) "-" (System/currentTimeMillis)))

(defn save-turn-record!
  "Persists one finished agent turn: `{:execution-id :agent :goal :status
   :result :fallback :events :activities}` (the Kimun `:activity` of each write of the turn) as EDN under `dir`. Returns the record
   (with `:record-path` added). Nil dir is a no-op returning nil."
  [dir agent-id goal {:keys [status result fallback events execution-id activities]}]
  (when dir
    (let [record {:execution-id (or execution-id (new-execution-id))
                  :agent agent-id
                  :goal goal
                  :status status
                  :result result
                  :fallback fallback
                  :events events
                  :activities (vec activities)}
          path (save-record! dir record)]
      (assoc record :record-path path))))

(defn save-record!
  "Writes `record` (a map with `:execution-id`) as EDN to
   `<dir>/<execution-id>.edn`, creating `dir` when needed. Returns the path."
  [dir record]
  (let [id (:execution-id record)]
    (when (str/blank? (str id))
      (throw (ex-info "record requires :execution-id" {:type :legos.records/missing-id})))
    (fs/create-dirs dir)
    (let [path (str (fs/path dir (str id ".edn")))]
      (spit path (pr-str record))
      path)))

(defn load-record
  "The record stored under `dir` for `id`, or nil when absent/unreadable."
  [dir id]
  (let [path (fs/path dir (str id ".edn"))]
    (when (fs/exists? path)
      (try (edn/read-string (slurp (str path)))
           (catch #?(:clj Exception :cljs js/Error) _ nil)))))

(defn list-records
  "Summaries of every record file in `dir`, sorted by execution id:
   `{:execution-id :status :agent}` (unreadable files report `:error`)."
  [dir]
  (if-not (fs/exists? dir)
    []
    (->> (fs/glob dir "*.edn")
         (map (fn [p]
                (let [id (str/replace (str (fs/file-name p)) #"\.edn$" "")]
                  (try
                    (let [r (edn/read-string (slurp (str p)))]
                      {:execution-id (or (:execution-id r) id)
                       :status (:status r)
                       :agent (:agent r)})
                    (catch #?(:clj Exception :cljs js/Error) e
                      {:execution-id id :error (ex-message e)})))))
         (sort-by :execution-id)
         vec)))
