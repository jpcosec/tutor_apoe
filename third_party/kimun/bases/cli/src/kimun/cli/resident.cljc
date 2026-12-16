(ns kimun.cli.resident
  "Per-project resident daemon for the `kimun` CLI: holds one warm process per
   project root (guarded by an exclusive `FileLock`), listens on a Unix domain
   socket for newline-delimited JSON requests, caches evaluated declarations,
   parsed documents, `(declare read)` responses, and live `open-project-session`
   instances keyed by fast filesystem stat signatures, and shuts down cleanly
   after an inactivity timeout."
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [kimun.cli.args :as args]
            [kimun.cli.client :as client]
            [kimun.cli.commands.declare :as declare-cmd]
            [kimun.cli.errors :as errors]
            [kimun.cli.main :as main]
            [kimun.out.interface.out :as out]
            [kimun.cli.specs :as specs]
            [kimun.ops.interface.plugins :as core-plugins]
            [kimun.ops.interface.workspace :as ws])
  (:import [java.io BufferedReader BufferedWriter File PrintWriter StringWriter]
           [java.net StandardProtocolFamily UnixDomainSocketAddress]
           [java.nio.channels Channels FileChannel ServerSocketChannel]
           [java.nio.file Paths StandardOpenOption]))

(defn- eval-code-of
  "Extracts S-expression string for `eval` from positional `tokens` and `opts`."
  [tokens opts cwd]
  (let [file-arg (or (:file opts) (:f opts))]
    (cond
      (and (string? file-arg) (not (str/blank? file-arg)))
      (let [raw (fs/path file-arg)
            p (if (fs/absolute? raw) raw (fs/path cwd raw))]
        (when-not (fs/regular-file? p)
          (throw (ex-info (str "S-expression file not found: " file-arg)
                          {:type :file/not-found :file file-arg})))
        (str/trim (slurp (str p))))

      :else
      (str/trim (str/join " " tokens)))))

(defn- eval-session-envelope
  "Evaluates `code` against live `session` and builds the exact `eval` envelope."
  [root session declaration-errors opts code]
  (let [{:keys [value mutated? backend summary]} (ws/eval-in-session session code)]
    (if (and (:read-only opts) mutated?)
      (out/failure :eval/read-only
                   "expression attempted to mutate the DB in --read-only mode"
                   {:backend backend}
                   3)
      (out/ok "eval"
              {:data (cond-> {:root (str root)
                              :backend backend
                              :value (core-plugins/safe-data value)
                              :summary summary}
                       (seq declaration-errors)
                       (assoc :declaration-errors (core-plugins/safe-data declaration-errors)))}))))

(defn- handle-eval
  "Handles `eval` / `'(...)'` inside the resident using a warm session."
  [root state-atom tokens opts cwd]
  (let [code (eval-code-of tokens opts cwd)]
    (if (str/blank? code)
      (main/run (into ["eval"] tokens) {} cwd)
      (let [sess-key (ws/session-key root opts)
            stat-sig (ws/current-signature! root state-atom)
            entry (ws/ensure-session! root state-atom sess-key stat-sig opts)
            _ (when-let [sf (:synced-files entry)] (reset! sf #{}))
            env (eval-session-envelope root (:session entry) (:declaration-errors entry) opts code)
            after-sig (ws/current-signature! root state-atom)]
        (ws/sync-after-command! root state-atom sess-key entry stat-sig after-sig opts)
        {:envelope env :fmt (or (:format opts) "json") :debug (boolean (:debug opts))}))))

(defn- handle-governed-plugin
  "Executes governed plugin command (`group` / `sub`) against the resident's
   warm session for `opts`. Returns nil when `group` is not a declared plugin."
  [root state-atom group sub args opts ctx]
  (let [sess-key (ws/session-key root opts)
        stat-sig (ws/current-signature! root state-atom)
        entry (ws/ensure-session! root state-atom sess-key stat-sig opts)
        _ (when-let [sf (:synced-files entry)] (reset! sf #{}))]
    (when-let [env (core-plugins/dispatch-governed-in-session (:session entry) group sub args opts ctx)]
      (let [after-sig (ws/current-signature! root state-atom)]
        (ws/sync-after-command! root state-atom sess-key entry stat-sig after-sig opts)
        {:envelope env :fmt (or (:format opts) "json") :debug (boolean (:debug opts))}))))

(defn- handle-declare-read
  "Handles project-wide `declare read` via cached envelope + stat signature."
  [root state-atom ctx opts]
  (let [stat-sig (ws/current-signature! root state-atom)
        cached (:declare-read-cache @state-atom)]
    (if (and cached (= stat-sig (:stat-sig cached)))
      {:envelope (:envelope cached) :fmt (or (:format opts) "json") :debug (boolean (:debug opts))}
      (let [{:keys [eval-cache reading-mem-cache]} @state-atom
            env (declare-cmd/read-files [] opts (assoc ctx
                                                        :eval-cache eval-cache
                                                        :reading-mem-cache reading-mem-cache))]
        (swap! state-atom assoc :declare-read-cache {:stat-sig stat-sig :envelope env})
        {:envelope env :fmt (or (:format opts) "json") :debug (boolean (:debug opts))}))))

(defn- handle-declare-add
  "Handles `declare add` inside the resident using the local `decl-graph`,
   incremental `:declare-read-cache` patching, and incremental session sync."
  [root state-atom pos-args opts ctx]
  (let [graph (ws/ensure-decl-graph! root state-atom)
        {:keys [eval-cache]} @state-atom
        env (declare-cmd/add-form pos-args opts (assoc ctx :eval-cache eval-cache :decl-graph graph))]
    (when (true? (get-in env [:data :added]))
      (let [m (meta env)
            add-data (:data env)
            rel (:file add-data)
            new-st (ws/file-stat root rel)
            after-res (:kimun.declare/after m)
            updated-graph (:kimun.declare/graph m)
            affected-files (:kimun.declare/affected-files m)]
        (when updated-graph
          (swap! state-atom (fn [s]
                              (-> s
                                  (assoc :decl-graph updated-graph)
                                  (assoc-in [:decl-graph-stats rel] new-st)))))
        (ws/patch-declare-read-cache! state-atom rel new-st add-data after-res affected-files)
        (ws/sync-sessions-after-add! root state-atom add-data after-res new-st affected-files)))
    {:envelope env :fmt (or (:format opts) "json") :debug (boolean (:debug opts))}))

(defn- handle-declare-remove
  "Handles `declare remove` inside the resident using the local `decl-graph`,
   `:declare-read-cache` patching/invalidation, and open-session reload."
  [root state-atom pos-args opts ctx]
  (let [graph (ws/ensure-decl-graph! root state-atom)
        {:keys [eval-cache reading-mem-cache sessions]} @state-atom
        env (declare-cmd/remove-form pos-args opts (assoc ctx :eval-cache eval-cache :decl-graph graph))]
    (when (true? (get-in env [:data :removed]))
      (let [m (meta env)
            rem-data (:data env)
            rel (:file rem-data)
            new-st (ws/file-stat root rel)
            after-res (:kimun.declare/after m)
            updated-graph (:kimun.declare/graph m)
            affected-files (:kimun.declare/affected-files m)]
        (when updated-graph
          (swap! state-atom (fn [s]
                              (-> s
                                  (assoc :decl-graph updated-graph)
                                  (assoc-in [:decl-graph-stats rel] new-st)))))
        (ws/patch-declare-read-cache! state-atom rel new-st rem-data after-res affected-files)
        (doseq [[sess-key {:keys [session]}] sessions]
          (ws/reload-session! root state-atom sess-key session eval-cache reading-mem-cache))))
    {:envelope env :fmt (or (:format opts) "json") :debug (boolean (:debug opts))}))

(defn- render-run-result
  "Converts `{:envelope :fmt :debug}` into `{:output :err :exit :streamed}`."
  [{:keys [envelope fmt debug]}]
  (let [err-str (when-let [t (and debug (:throwable (meta envelope)))]
                  (let [sw (StringWriter.)]
                    (.printStackTrace ^Throwable t (PrintWriter. sw true))
                    (str sw)))
        streamed? (boolean (:streamed (meta envelope)))
        output (if streamed? "" (out/emit envelope fmt))]
    (cond-> {:output output
             :exit (out/exit-code envelope)
             :streamed streamed?}
      err-str (assoc :err err-str))))

(defn- run-in-resident
  "Executes one forwarded CLI request `{:argv :env :cwd}` inside the resident."
  [root state-atom {:keys [argv env cwd]}]
  (let [argv (vec argv)
        env-m (into {} (for [[k v] env] [(name k) (str v)]))
        cwd-str (or cwd root)
        parsed (errors/wrap #(args/parse argv env-m specs/group-specs))]
    (if (false? (:ok parsed))
      (render-run-result {:envelope parsed
                          :fmt (let [v (second (drop-while #(not= "--format" %) argv))]
                                 (if (contains? args/formats v) v "json"))
                          :debug false})
      (let [{:keys [args opts]} parsed
            [group sub] args
            ctx {:env env-m :cwd cwd-str}
            res (errors/wrap
                 #(cond
                    (and (= "eval" group) (not (:stdin opts)))
                    (handle-eval root state-atom (if (some? sub) (vec (cons sub (drop 2 args))) (vec (drop 2 args))) opts cwd-str)

                    (and (string? group) (str/starts-with? (str/triml group) "(") (not (:stdin opts)))
                    (handle-eval root state-atom (vec args) opts cwd-str)

                    (and (= "declare" group) (= "read" sub) (empty? (drop 2 args)) (not (:declared-only opts)))
                    (handle-declare-read root state-atom ctx opts)

                    (and (= "declare" group) (= "add" sub))
                    (handle-declare-add root state-atom (vec (drop 2 args)) opts ctx)

                    (and (= "declare" group) (= "remove" sub))
                    (handle-declare-remove root state-atom (vec (drop 2 args)) opts ctx)

                    (and (string? group)
                         (not (contains? main/groups group))
                         (not= "help" group)
                         (not (str/starts-with? (str/triml group) "("))
                         (core-plugins/has-project-sources? root))
                    (or (handle-governed-plugin root state-atom group sub (vec (drop 2 args)) opts ctx)
                        (main/run argv env-m cwd-str))

                    :else
                    (main/run argv env-m cwd-str)))]
        (if (contains? res :envelope)
          (render-run-result res)
          (render-run-result {:envelope res :fmt (or (:format opts) "json") :debug (boolean (:debug opts))}))))))

(defn serve-loop
  "Starts and runs the single-instance Unix socket server for `root` until
   stopped or idle for `idle-ms`. Returns 0 on clean exit or 1 if another
   resident already owns `lock-path`."
  [{:keys [root socket-path lock-path meta-path idle-ms]}]
  (let [root (str (fs/real-path (fs/absolutize (or root "."))))
        sock-file (fs/path socket-path)
        lock-file (fs/path lock-path)
        meta-file (when meta-path (fs/path meta-path))
        idle-ms (long (or idle-ms client/default-idle-ms))]
    (fs/create-dirs (fs/parent lock-file))
    (fs/create-dirs (fs/parent sock-file))
    (let [lock-ch (FileChannel/open (Paths/get (str lock-file) (into-array String []))
                                    (into-array StandardOpenOption [StandardOpenOption/CREATE StandardOpenOption/WRITE]))
          flock (.tryLock lock-ch)]
      (if-not flock
        (do (.close lock-ch) 1)
        (let [state-atom (atom {:eval-cache (atom {})
                                :reading-mem-cache (atom {})
                                :decl-graph nil
                                :decl-graph-stats nil
                                :declare-read-cache nil
                                :sessions {}
                                :last-active (System/currentTimeMillis)
                                :running true})
              _ (fs/delete-if-exists sock-file)
              server (ServerSocketChannel/open StandardProtocolFamily/UNIX)
              cleanup! (fn []
                         (swap! state-atom assoc :running false)
                         (try (.close server) (catch Throwable _ nil))
                         (ws/close-sessions! state-atom)
                         (try (fs/delete-if-exists sock-file) (catch Throwable _ nil))
                         (when meta-file
                           (try (fs/delete-if-exists meta-file) (catch Throwable _ nil)))
                         (try (.release flock) (catch Throwable _ nil))
                         (try (.close lock-ch) (catch Throwable _ nil)))]
          (try
            (.bind server (UnixDomainSocketAddress/of (str sock-file)))
            (when meta-file
              (spit (str meta-file) (pr-str {:pid (.pid (java.lang.ProcessHandle/current))
                                             :root root
                                             :socket (str sock-file)
                                             :started-at (str (java.time.Instant/now))
                                             :idle-ms idle-ms})))
            (.addShutdownHook (Runtime/getRuntime) (Thread. ^Runnable cleanup!))
            (doto (Thread. ^Runnable
                           (fn []
                             (loop []
                               (Thread/sleep (max 50 (min 1000 (quot idle-ms 4))))
                               (when (:running @state-atom)
                                 (let [elapsed (- (System/currentTimeMillis) (:last-active @state-atom))]
                                   (if (>= elapsed idle-ms)
                                     (cleanup!)
                                     (recur))))))
                           "kimun-resident-idle")
              (.setDaemon true)
              (.start))
            (loop []
              (when (:running @state-atom)
                (let [conn (try (.accept server) (catch Throwable _ nil))]
                  (when conn
                    (try
                      (swap! state-atom assoc :last-active (System/currentTimeMillis))
                      (let [r (BufferedReader. (Channels/newReader conn "UTF-8"))
                            w (BufferedWriter. (Channels/newWriter conn "UTF-8"))
                            line (.readLine r)
                            req (when line (json/parse-string line true))
                            op (:op req)]
                        (cond
                          (= "ping" op)
                          (do (.write w (str (json/generate-string {:ok true
                                                                    :pid (.pid (java.lang.ProcessHandle/current))
                                                                    :groups (vec (sort (keys main/groups)))}) "\n"))
                              (.flush w))

                          (= "status" op)
                          (let [{:keys [sessions last-active]} @state-atom]
                            (.write w (str (json/generate-string
                                            {:ok true
                                             :pid (.pid (java.lang.ProcessHandle/current))
                                             :root root
                                             :groups (vec (sort (keys main/groups)))
                                             :sessions (count sessions)
                                             :last-syncs (ws/sessions-status state-atom)
                                             :idle-ms idle-ms
                                             :idle-elapsed-ms (- (System/currentTimeMillis) last-active)})
                                           "\n"))
                            (.flush w))

                          (= "stop" op)
                          (do (.write w (str (json/generate-string {:ok true :stopped true}) "\n"))
                              (.flush w)
                              (swap! state-atom assoc :running false))

                          (= "run" op)
                          (client/write-response! w (run-in-resident root state-atom req))

                          :else
                          (do (.write w (str (json/generate-string {:ok false :exit 6 :error "unknown resident op"}) "\n"))
                              (.flush w))))
                      (catch Throwable t
                        (try
                          (let [w (BufferedWriter. (Channels/newWriter conn "UTF-8"))]
                            (.write w (str (json/generate-string {:ok false :exit 70 :error (or (ex-message t) (str t))}) "\n"))
                            (.flush w))
                          (catch Throwable _ nil)))
                      (finally
                        (try (.close conn) (catch Throwable _ nil))
                        (swap! state-atom assoc :last-active (System/currentTimeMillis))))
                    (when (:running @state-atom)
                      (recur))))))
            0
            (finally
              (cleanup!))))))))

(defn- resolve-paths
  "Computes resident root and runtime paths from `opts` and `ctx`."
  [opts {:keys [env cwd]}]
  (let [root (or (when-let [r (:root opts)]
                   (str (fs/real-path (fs/absolutize r))))
                 (client/project-root-fast [] (or cwd ".")))
        paths (client/runtime-paths (or env {}) root)]
    {:root root
     :socket (or (:socket opts) (:socket paths))
     :lock (or (:lock opts) (:lock paths))
     :meta (when-not (:socket opts) (:meta paths))}))

(defn dispatch
  "Dispatches `kimun resident [status|stop|start]`."
  [sub args opts ctx]
  (let [action (or sub "status")
        {:keys [root socket lock meta]} (resolve-paths opts ctx)]
    (if (seq args)
      (out/failure :cli/usage
                   (str "`resident " action "` takes no positional arguments, got " (pr-str (vec args)))
                   {:group "resident" :subcommand action :args (vec args)} 6)
      (case action
      "status"
      (let [resp (try (client/send-request socket {:op "status"}) (catch Throwable _ nil))]
        (out/ok "resident status"
                {:data (if resp
                         (let [rg (set (:groups resp))
                               missing (when (seq rg)
                                         (vec (sort (remove rg (keys main/groups)))))]
                           (cond-> (assoc resp :running true :socket socket)
                             (seq missing) (assoc :missing-groups missing :stale? true)))
                         {:running false :root root :socket socket})}))

      "stop"
      (let [resp (try (client/send-request socket {:op "stop"}) (catch Throwable _ nil))]
        (out/ok "resident stop"
                {:data (if resp
                         {:stopped true :root root :socket socket}
                         {:stopped false :running false :root root :socket socket})}))

      "start"
      (let [idle-ms (if-let [v (:idle-ms opts)]
                      (Long/parseLong (str v))
                      client/default-idle-ms)
            code (serve-loop {:root root :socket-path socket :lock-path lock :meta-path meta :idle-ms idle-ms})]
        (if (zero? code)
          (out/ok "resident start" {:data {:root root :socket socket :stopped true}})
          (out/failure :resident/already-running
                       (str "a resident is already running for " root)
                       {:root root :socket socket :lock lock}
                       4)))

        (out/failure :cli/usage
                     (str "unknown subcommand `resident " action "`; expected: status, stop, start")
                     {:group "resident" :subcommand action :known ["status" "stop" "start"]}
                     6)))))

(defn -main
  "CLI entry point when spawned as `bb -m kimun.cli.resident`."
  [& argv]
  (let [env (System/getenv)
        cwd (System/getProperty "user.dir")
        {:keys [opts]} (args/parse (vec argv) env specs/group-specs)
        {:keys [root socket lock meta]} (resolve-paths opts {:env env :cwd cwd})
        idle-ms (if-let [v (:idle-ms opts)]
                  (Long/parseLong (str v))
                  client/default-idle-ms)
        code (serve-loop {:root root :socket-path socket :lock-path lock :meta-path meta :idle-ms idle-ms})]
    (System/exit code)))
