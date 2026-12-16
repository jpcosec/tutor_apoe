(ns kimun.cli.commands.stores
  "Store-free CLI group for anchor freshness, Sostén health, and git change
   monitoring (`seen`, `changed`, `sense`, `health`, `heartbeat`) over `.kimun/seen.edn`,
   `kimun.kernel.ports.git`, and the read-only Kernel SDK (`anchors`, `certainty`,
   `consequences`)."
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.string :as str]
            [kimun.cli.errors :as errors]
            [kimun.out.interface.out :as out]
            [kimun.base.interface.err :as err]
            [kimun.ops.interface.author :as author]
            [kimun.ops.interface.ingest :as ingest]
            [kimun.ops.interface.detector :as detector]
            [kimun.ops.interface.plugins :as plugins]
            [kimun.ops.interface.stores :as ops-stores]))

(defn seen
  "`stores seen [--set COMMIT]`: reads or updates `<store>/seen.edn` (`kimun.kernel.ports.seen`).
   Without `--set`: `{:commit sha-or-nil :head head :behind bool}`. With `--set COMMIT`:
   atomically writes `seen.edn` and returns `{:previous prev :commit sha :head head :behind bool}`."
  [args opts {:keys [env cwd]}]
  (let [root (plugins/project-root (or cwd "."))
        sdir (ops-stores/seen-dir root opts env)
        setv (:set opts)]
    (when (or (seq args) (> (count setv) 1))
      (err/raise :cli/usage "`stores seen` takes no positional argument and at most one --set COMMIT"
                 {:group "stores" :subcommand "seen"}))
    (out/ok "stores seen" {:data (if setv
                                   (ops-stores/set-pointer! root sdir (first setv))
                                   (ops-stores/pointer root sdir))})))

(defn changed
  "`stores changed [--since COMMIT]`: lists files changed in git since COMMIT
   (default: `seen.edn` pointer) together with Sostén anchor rows for each path."
  [_args opts {:keys [env cwd]}]
  (let [since (:since opts)
        _ (when-not (or (nil? since) (and (string? since) (seq since)))
            (err/raise :cli/usage "`stores changed --since` needs a COMMIT" {:group "stores" :subcommand "changed"}))
        root (plugins/project-root (or cwd "."))
        sdir (ops-stores/seen-dir root opts env)]
    (out/ok "stores changed" {:data (ops-stores/changed-data root sdir since)})))

(defn- sense-data
  "Computes Sostén `{:mode :once :observed-at :certainty :consequences}` (+ `:changed` when in git)."
  [root sdir]
  (let [[cert cons] (ops-stores/eval-ro root '(certainty) '(consequences))
        chg (ops-stores/safe-git-changed root sdir)]
    (cond-> {:mode :once
             :observed-at (author/now-iso)
             :certainty cert
             :consequences cons}
      (some? chg) (assoc :changed chg))))

(defn sense
  "`stores sense [--once] [--full]`: read-only Sostén observation combining
   `(certainty)`, `(consequences)`, and git/anchor changes since baseline."
  [_args opts {:keys [env cwd]}]
  (let [root (plugins/project-root (or cwd "."))
        sdir (ops-stores/seen-dir root opts env)]
    (out/ok "stores sense" {:data (sense-data root sdir)})))

(defn health
  "`stores health [--full]`: Sostén anchor health verdict `{:verdict :status
   :moved :loose :missing}` (`needs-human` when any anchor fails to resolve,
   `degraded` when any supported node is `:moved` or `:loose`, else `ok`)."
  [args _opts {:keys [cwd]}]
  (when (seq args)
    (err/raise :cli/usage "`stores health` takes no positional arguments"
               {:group "stores" :subcommand "health" :args (vec args)}))
  (let [root (plugins/project-root (or cwd "."))
        [cert ancs] (ops-stores/eval-ro root '(certainty) '(anchors))
        moved (vec (sort (for [[k st] cert :when (= :moved st)] k)))
        loose (vec (sort (for [[k st] cert :when (= :loose st)] k)))
        missing (vec (distinct (sort (for [row ancs
                                           :when (not (contains? #{:resolved :anchored} (:status row)))]
                                       (:ref row)))))
        verdict (cond
                  (seq missing) "needs-human"
                  (or (seq moved) (seq loose)) "degraded"
                  :else "ok")]
    (out/ok "stores health" {:data {:verdict verdict
                                    :status verdict
                                    :moved moved
                                    :loose loose
                                    :missing missing}})))

(defn- parse-interval
  "Parses `--interval SECONDS` (default 30, allowed 0.1..86400) to milliseconds, or nil."
  [raw]
  (cond
    (nil? raw) 30000
    (number? raw) (when (<= 0.1 raw 86400.0) (long (* 1000.0 (double raw))))
    (string? raw) (try
                    (let [v (Double/parseDouble (str/trim raw))]
                      (when (<= 0.1 v 86400.0) (long (* 1000.0 v))))
                    (catch Exception _ nil))
    :else nil))

(defn- parse-beats
  "Parses `--beats N` to positive integer or nil when absent, or `:invalid`."
  [raw]
  (cond
    (nil? raw) nil
    (integer? raw) (if (pos? raw) (long raw) :invalid)
    (string? raw) (try
                    (let [n (Long/parseLong (str/trim raw))]
                      (if (pos? n) n :invalid))
                    (catch Exception _ :invalid))
    :else :invalid))

(defn- emit-line!
  "Writes compact JSON line `record` to stdout and returns false on closed pipe."
  [record]
  (try
    (println (json/generate-string record))
    (flush)
    (not (.checkError System/out))
    (catch java.io.IOException _ false)))

(defn- beat-data
  "Computes one heartbeat observation from the resident `detector` (`tick!`)
   plus optional git change summary, keeping `stores sense` `:data` identical."
  [detector root sdir full?]
  (let [t (detector/tick! detector {:full? full?})
        chg (ops-stores/safe-git-changed root sdir)]
    {:data (cond-> {:mode :once
                    :observed-at (:observed-at t)
                    :certainty (:certainty t)
                    :consequences (:consequences t)}
             (some? chg) (assoc :changed chg))
     :detector {:mode (:mode t)
                :ticks (:ticks t)
                :events (:events t)
                :actions (:actions t)}}))

(defn heartbeat
  "`stores heartbeat [--interval SECONDS] [--beats N] [--full]`: repeats resident
   detector observations as NDJSON (`started`, `beat`|`error`, `stopped`) with
   `{:streamed true}` metadata."
  [_args opts {:keys [env cwd]}]
  (let [interval-ms (or (parse-interval (:interval opts))
                        (err/raise :cli/usage
                                   (str "--interval needs seconds between 0.1 and 86400, got `" (:interval opts) "`")
                                   {:option "interval" :value (:interval opts)}))
        beats (let [b (parse-beats (:beats opts))]
                (if (= :invalid b)
                  (err/raise :cli/usage
                             (str "--beats needs a positive integer, got `" (:beats opts) "`")
                             {:option "beats" :value (:beats opts)})
                  b))
        root (plugins/project-root (or cwd "."))
        sdir (ops-stores/seen-dir root opts env)
        full? (boolean (:full opts))
        detector-box (atom nil)
        stop (promise)
        done (promise)
        hook (Thread. (fn [] (deliver stop true) (deref done 2000 nil)))
        runtime (Runtime/getRuntime)]
    (.addShutdownHook runtime hook)
    (try
      (emit-line! {:event "started" :started-at (author/now-iso) :interval-ms interval-ms :beats beats})
      (let [det (detector/open-detector root {:tolerant? true :memory? true})]
        (reset! detector-box det)
        (loop [n 0 errors 0]
          (if (or (realized? stop) (and beats (>= n beats)))
            (do
              (emit-line! {:event "stopped" :stopped-at (author/now-iso) :beats n :errors errors :reason "completed"})
              (with-meta (out/ok "stores heartbeat" {:data {:beats n :errors errors}})
                {:streamed true}))
            (let [b-box (atom nil)
                  res (errors/wrap #(let [b (beat-data det root sdir full?)]
                                      (reset! b-box b)
                                      (out/ok "stores sense" {:data (:data b)})))
                  ok? (:ok res)
                  _ (emit-line! (if ok?
                                  {:event "beat"
                                   :beat (inc n)
                                   :at (author/now-iso)
                                   :data (:data res)
                                   :detector (:detector @b-box)}
                                  {:event "error" :beat (inc n) :at (author/now-iso) :error (:error res)}))
                  errs' (if ok? errors (inc errors))
                  n' (inc n)]
              (when-not (and beats (>= n' beats))
                (deref stop interval-ms false))
              (recur n' errs')))))
      (finally
        (when-let [d @detector-box]
          (try (detector/close-detector! d) (catch Throwable _ nil)))
        (deliver done true)
        (try (.removeShutdownHook runtime hook) (catch IllegalStateException _ nil))))))

(def spec
  "Options of the `stores` group."
  {:set {:ref "COMMIT" :desc "Commit to record in seen.edn (stores seen)" :coerce [:string]}
   :since {:ref "COMMIT" :desc "Commit to compare the working tree with (stores changed; default: pointer)"}
   :full {:desc "Inspect every node/anchor without scope filtering (stores sense, health, heartbeat)" :coerce :boolean}
   :once {:desc "Make single observation explicit (stores sense; no daemon)" :coerce :boolean}
   :interval {:ref "SECONDS" :desc "Seconds between observations (stores heartbeat; default 30, minimum 0.1)"}
   :beats {:ref "N" :desc "Stop after N observations (stores heartbeat; default: until interrupted)"}
   :from-v1 {:ref "PATH" :desc "SLDB v1 store (a .sldb directory) to read (stores ingest)"}})

(defn ingest-v1
  "`stores ingest --from-v1 PATH`: reads an SLDB v1 store (`.sldb`) and emits its documents as
   kimun document records, with every dropped document or field in `:lost` and its reason
   (docs/v2/12 `RS1`; `kimun.ops.ingest`). Read-only: nothing under PATH is written."
  [_args opts {:keys [cwd]}]
  (let [from (or (:from-v1 opts)
                 (err/raise :cli/usage
                            "`stores ingest` needs --from-v1 PATH (the .sldb directory to read)"
                            {:group "stores" :subcommand "ingest"}))]
    (out/ok "stores ingest"
            {:data (ingest/ingest (str (fs/path (or cwd ".") from)))})))

(def commands
  "Subcommand name -> handler fn."
  {"seen" seen
   "changed" changed
   "sense" sense
   "health" health
   "heartbeat" heartbeat
   "ingest" ingest-v1})

(defn dispatch
  "Runs subcommand `sub` of `stores` (`seen`, `changed`, `sense`, `health`, `heartbeat`, or `ingest`)."
  [sub args opts ctx]
  (if-let [f (get commands sub)]
    (f (vec args) opts ctx)
    (out/failure :cli/usage
                 (str (if sub (str "unknown subcommand `stores " sub "`") "missing subcommand for `stores`")
                      "; expected one of: " (str/join ", " (sort (keys commands))))
                 {:group "stores" :subcommand sub :known (vec (sort (keys commands)))}
                 6)))
