(ns kimun.cli.code-mode-worker
  "Subprocess worker entry point for `kimun code eval` (`bb -cp ... -m
   kimun.cli.code-mode-worker`): reads one EDN request `{:code :cwd :env}` from
   stdin, wires the 11 read-only `sdk/*` adapters over `kimun.cli.main/run`,
   evaluates via `kimun.face.code-mode/eval-code`, and prints one EDN
   result envelope to stdout."
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [kimun.cli.errors :as errors]
            [kimun.cli.main :as main]
            [kimun.out.interface.out :as out]
            [kimun.base.interface.err :as err]
            [kimun.code-mode.interface.code-mode :as code-mode]))

(defn- opt-val
  "Fetches `k` from `opts` supporting keyword, string, and underscore variants."
  [opts k]
  (when (map? opts)
    (let [n (name k)
          u (str/replace n "-" "_")]
      (cond
        (contains? opts k) (get opts k)
        (contains? opts n) (get opts n)
        (contains? opts (keyword u)) (get opts (keyword u))
        (contains? opts u) (get opts u)
        :else nil))))

(defn- parse-files
  "Extracts and validates `:files` from `opts` (a map or sequential of paths)."
  [fn-name opts]
  (let [raw (cond
              (nil? opts) nil
              (sequential? opts) opts
              (map? opts) (opt-val opts :files)
              :else (err/raise :code-mode/eval
                               (str fn-name " expects an options map, got " (pr-str opts))
                               {:fn fn-name}))]
    (when (some? raw)
      (when-not (and (sequential? raw) (every? string? raw))
        (err/raise :code-mode/eval
                   (str fn-name " :files must be a sequence of path strings")
                   {:fn fn-name :files raw}))
      (vec raw))))

(defn- parse-bool
  "Validates optional boolean option `k` from `opts`."
  [fn-name opts k]
  (let [v (opt-val opts k)]
    (when (some? v)
      (when-not (boolean? v)
        (err/raise :code-mode/eval
                   (str fn-name " :" (name k) " must be a boolean")
                   {:fn fn-name :option k}))
      v)))

(defn- parse-opt-string
  "Validates optional non-blank string option `k` from `opts`."
  [fn-name opts k]
  (let [v (opt-val opts k)]
    (when (some? v)
      (when-not (and (string? v) (not (str/blank? v)))
        (err/raise :code-mode/eval
                   (str fn-name " :" (name k) " must be a non-empty string")
                   {:fn fn-name :option k}))
      v)))

(defn- check-map-opts!
  "Ensures `opts` is nil or a map for functions that do not take a file seq directly."
  [fn-name opts]
  (when (and (some? opts) (not (map? opts)))
    (err/raise :code-mode/eval
               (str fn-name " expects an options map, got " (pr-str opts))
               {:fn fn-name})))

(defn- req-string
  "Validates required string argument `v` (allowing symbols for `term`)."
  [fn-name arg-name v allow-symbol?]
  (let [s (if (and allow-symbol? (symbol? v)) (str v) v)]
    (when-not (and (string? s) (not (str/blank? s)))
      (err/raise :code-mode/eval
                 (str fn-name " requires a non-empty " arg-name " string")
                 {:fn fn-name :arg arg-name}))
    s))

(defn- run-on-root-thread
  "Runs `f` on a fresh daemon thread without SCI's dynamic bindings so Babashka
   host code (e.g. `proxy` in `kimun.kernel.ports.lazy`) sees the root runtime context."
  [f]
  (let [p (promise)]
    (doto (Thread. (fn []
                     (deliver p (try {:val (f)}
                                     (catch Throwable t {:err t}))))
                   "kimun-sdk-host-call")
      (.setDaemon true)
      (.start))
    (let [{:keys [val err]} @p]
      (if err (throw err) val))))

(defn- call-cli!
  "Invokes read-only CLI command `argv` via `kimun.cli.main/run`; returns `:data`
   or raises `:code-mode/eval` carrying `:sdk-error`."
  [env cwd argv]
  (let [envelope (:envelope (run-on-root-thread #(main/run argv env cwd)))]
    (if (:ok envelope)
      (:data envelope)
      (let [{:keys [type message data]} (:error envelope)]
        (err/raise :code-mode/eval
                   (or message (str "kimun command failed: " (str/join " " argv)))
                   {:sdk-error {:type type :message message :data data :exit (:exit envelope)}})))))

(defn sdk-fns-for
  "Builds the map of the 11 read-only `sdk/*` adapter functions bound to `env` and `cwd`."
  [env cwd]
  (let [about-impl
        (fn [term opts]
          (check-map-opts! "sdk/about" opts)
          (let [t (req-string "sdk/about" "term" term true)
                exact? (parse-bool "sdk/about" opts :exact)
                files (parse-files "sdk/about" opts)
                argv (cond-> ["declare" "about"]
                       exact? (conj "--exact")
                       true (conj "--")
                       true (conj t)
                       (seq files) (into files))]
            (call-cli! env cwd argv)))
        about-path-impl
        (fn [path opts]
          (check-map-opts! "sdk/about-path" opts)
          (let [p (req-string "sdk/about-path" "path" path false)
                files (parse-files "sdk/about-path" opts)
                argv (cond-> ["declare" "about" "--path" p]
                       (seq files) (-> (conj "--") (into files)))]
            (call-cli! env cwd argv)))]
    {:catalog (fn [] code-mode/catalog)
     :read (fn
             ([] (call-cli! env cwd ["declare" "read"]))
             ([opts]
              (let [files (parse-files "sdk/read" opts)
                    declared-only? (parse-bool "sdk/read" opts :declared-only)
                    argv (cond-> ["declare" "read"]
                           declared-only? (conj "--declared-only")
                           (seq files) (-> (conj "--") (into files)))]
                (call-cli! env cwd argv))))
     :anchors (fn
                ([] (call-cli! env cwd ["declare" "anchors"]))
                ([opts]
                 (let [files (parse-files "sdk/anchors" opts)
                       since (parse-opt-string "sdk/anchors" opts :since)
                       argv (cond-> ["declare" "anchors"]
                              since (into ["--since" since])
                              (seq files) (-> (conj "--") (into files)))]
                   (call-cli! env cwd argv))))
     :terms (fn
              ([] (call-cli! env cwd ["declare" "terms"]))
              ([opts]
               (let [files (parse-files "sdk/terms" opts)
                     argv (cond-> ["declare" "terms"]
                            (seq files) (-> (conj "--") (into files)))]
                 (call-cli! env cwd argv))))
     :about (fn
              ([term] (about-impl term {}))
              ([term opts] (about-impl term opts)))
     :about-path (fn
                   ([path] (about-path-impl path {}))
                   ([path opts] (about-path-impl path opts)))
     :members (fn [pattern]
                (let [pat (req-string "sdk/members" "pattern" pattern false)]
                  (call-cli! env cwd ["declare" "members" "--" pat])))
     :changed (fn
                ([] (call-cli! env cwd ["stores" "changed"]))
                ([opts]
                 (check-map-opts! "sdk/changed" opts)
                 (let [since (parse-opt-string "sdk/changed" opts :since)
                       argv (cond-> ["stores" "changed"]
                              since (into ["--since" since]))]
                   (call-cli! env cwd argv))))
     :seen (fn [] (call-cli! env cwd ["stores" "seen"]))
     :grep (fn
              ([pattern] (let [p (req-string "sdk/grep" "pattern" pattern false)]
                           (call-cli! env cwd ["grep" "--" p])))
              ([pattern opts]
               (check-map-opts! "sdk/grep" opts)
               (let [p (req-string "sdk/grep" "pattern" pattern false)
                     literal? (parse-bool "sdk/grep" opts :literal)
                     ignore-case? (parse-bool "sdk/grep" opts :ignore-case)
                     context (opt-val opts :context)
                     limit (opt-val opts :limit)
                     raw-glob (opt-val opts :glob)
                     globs (cond
                             (nil? raw-glob) []
                             (string? raw-glob) [raw-glob]
                             (and (sequential? raw-glob) (every? string? raw-glob)) (vec raw-glob)
                             :else (err/raise :code-mode/eval
                                              "sdk/grep :glob must be a string or a sequence of strings"
                                              {:fn "sdk/grep" :glob raw-glob}))]
                 (when (and (some? context) (not (integer? context)))
                   (err/raise :code-mode/eval "sdk/grep :context must be an integer" {:fn "sdk/grep" :context context}))
                 (when (and (some? limit) (not (integer? limit)))
                   (err/raise :code-mode/eval "sdk/grep :limit must be an integer" {:fn "sdk/grep" :limit limit}))
                 (call-cli! env cwd (cond-> ["grep"]
                                      true (into (mapcat (fn [g] ["--glob" g]) globs))
                                      literal? (conj "--literal")
                                      ignore-case? (conj "--ignore-case")
                                      (some? context) (into ["--context" (str context)])
                                      (some? limit) (into ["--limit" (str limit)])
                                      true (into ["--" p]))))))
     :health (fn
               ([] (call-cli! env cwd ["stores" "health"]))
               ([opts]
                (check-map-opts! "sdk/health" opts)
                (let [full? (parse-bool "sdk/health" opts :full)
                      argv (cond-> ["stores" "health"]
                             full? (conj "--full"))]
                  (call-cli! env cwd argv))))}))

(defn evaluate-payload
  "Evaluates a decoded worker request `{:code :cwd :env}` and returns a CLI envelope."
  [payload]
  (when-not (map? payload)
    (err/raise :code-mode/syntax "worker payload must be an EDN map" {:got (str (type payload))}))
  (let [{:keys [code cwd env]} payload
        env' (into {} (for [[k v] (or env {}) :when (and k v)] [(str k) (str v)]))
        cwd' (str (or cwd (System/getProperty "user.dir")))
        result (code-mode/eval-code {:code code
                                     :sdk-fns (sdk-fns-for env' cwd')})]
    (out/ok "code eval" {:data result})))

(defn -main
  "Worker CLI entry point: reads one EDN request from stdin, writes one EDN envelope to stdout."
  [& _args]
  (let [stdout *out*]
    (binding [*out* *err*]
      (let [envelope (errors/wrap
                      (fn []
                        (let [raw (slurp *in*)
                              payload (try
                                        (edn/read-string raw)
                                        (catch Throwable e
                                          (err/raise :code-mode/syntax
                                                     (str "invalid worker EDN payload: " (ex-message e))
                                                     {})))]
                          (evaluate-payload payload))))]
        (.write ^java.io.Writer stdout (str (pr-str envelope) "\n"))
        (.flush ^java.io.Writer stdout)
        (System/exit (out/exit-code envelope))))))
