(ns kimun.cli.client
  "Thin resident-forwarding client for `kimun` CLI invocations: computes the
   project root without spawning git, locates or starts the per-project resident
   process over a Unix domain socket (closing inherited FDs > 2 so external
   file locks never leak), forwards the command as one JSON line, and falls back
   transparently to in-process execution on any transport error."
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.io BufferedReader BufferedWriter File]
           [java.lang ProcessBuilder$Redirect]
           [java.net StandardProtocolFamily UnixDomainSocketAddress]
           [java.nio.channels Channels SocketChannel]
           [java.security MessageDigest]))

(def default-idle-ms
  "Default inactivity timeout (5 minutes) before a resident exits."
  300000)

(defn- store-opt
  "Extracts `--store PATH` or `--store=PATH` from `argv`, or nil."
  [argv]
  (loop [xs (seq argv)]
    (when-let [t (first xs)]
      (cond
        (= t "--") nil
        (= t "--store") (second xs)
        (str/starts-with? t "--store=") (subs t 8)
        :else (recur (next xs))))))

(defn project-root-fast
  "Resolves the project root for `argv` and `cwd` using filesystem checks only
   (no git subprocess): honors `--store`, else walks up from `cwd` for `kimun/`
   or `.kimun/`, else `.git`, else `cwd`."
  [argv cwd]
  (let [cwd-abs (fs/real-path (fs/absolutize (or cwd ".")))]
    (if-let [s (store-opt argv)]
      (let [sp (fs/absolutize (if (fs/absolute? s) (fs/path s) (fs/path cwd-abs s)))
            sp-real (if (fs/exists? sp) (fs/real-path sp) (fs/normalize sp))]
        (if (= ".kimun" (str (fs/file-name sp-real)))
          (str (or (fs/parent sp-real) sp-real))
          (str sp-real)))
      (let [ancestors (take-while some? (iterate fs/parent cwd-abs))
            with-kimun (first (filter #(or (fs/directory? (fs/path % "kimun"))
                                           (fs/directory? (fs/path % ".kimun")))
                                      ancestors))
            with-git (when-not with-kimun
                       (first (filter #(fs/exists? (fs/path % ".git")) ancestors)))]
        (str (or with-kimun with-git cwd-abs))))))

(defn- sha256-hex16
  "First 16 hex characters of SHA-256 of UTF-8 string `s`."
  [s]
  (let [md (MessageDigest/getInstance "SHA-256")
        bs (.digest md (.getBytes (str s) "UTF-8"))]
    (apply str (map #(format "%02x" (bit-and % 0xff)) (take 8 bs)))))

(defn runtime-paths
  "Returns `{:dir :socket :lock :meta}` outside the project tree for `root`."
  [env root]
  (let [base (or (not-empty (get env "KIMUN_RESIDENT_DIR"))
                 (not-empty (get env "XDG_RUNTIME_DIR"))
                 (System/getProperty "java.io.tmpdir"))
        dir (fs/path base "kimun-resident" (sha256-hex16 root))]
    {:dir (str dir)
     :socket (str (fs/path dir "s"))
     :lock (str (fs/path dir "lock"))
     :meta (str (fs/path dir "meta.edn"))}))

(def ^:private non-forwardable-groups
  "First CLI tokens that must execute locally rather than through the resident."
  #{"help" "version" "repl" "serve" "mcp" "resident" "pod"})

(defn forwardable?
  "True when CLI `argv` under `env` should be forwarded to a per-project
   resident process."
  [argv env]
  (let [argv (vec argv)
        [g sub] argv
        before-dash (take-while #(not= "--" %) argv)]
    (boolean
     (and (not= "1" (get env "KIMUN_NO_RESIDENT"))
          (seq argv)
          (not (contains? non-forwardable-groups g))
          (not (and (= "stores" g) (= "heartbeat" sub)))
          (not-any? #{"--help" "-h" "--version" "--stdin"} before-dash)))))

(defn write-response!
  "Writes response map `resp` to `w`: one JSON line, its `:output` replaced by
   `:output-chars` (the length), then the output itself, raw. The output never goes
   inside the JSON: escaped there, a 23 MB `declare read` passed the JSON reader's
   20 M-char string limit, the client failed to parse it and silently ran the
   command locally (2026-12-09)."
  [^java.io.Writer w resp]
  (let [output (:output resp)]
    (.write w (str (json/generate-string (cond-> (dissoc resp :output)
                                           (string? output) (assoc :output-chars (count output))))
                   "\n"))
    (when (string? output) (.write w ^String output))
    (.flush w)))

(defn read-response
  "Reads a response written by `write-response!` from `r` (or a plain JSON line,
   from an older resident): the map with `:output` back, or nil when empty."
  [^BufferedReader r]
  (when-let [line (.readLine r)]
    (let [head (json/parse-string line true)]
      (if-let [n (:output-chars head)]
        (let [buf (char-array n)]
          (loop [off 0]
            (when (< off n)
              (let [k (.read r buf (int off) (int (- n off)))]
                (when (neg? k)
                  (throw (ex-info "resident response ended early" {:expected n :read off})))
                (recur (+ off k)))))
          (-> head (dissoc :output-chars) (assoc :output (String. buf))))
        head))))

(defn send-request
  "Sends one JSON request map over Unix domain socket `sock-path` and returns
   the response map (`read-response`), or nil on empty response."
  [sock-path req]
  (let [addr (UnixDomainSocketAddress/of (str sock-path))
        ch (SocketChannel/open StandardProtocolFamily/UNIX)]
    (try
      (when (.connect ch addr)
        (let [w (BufferedWriter. (Channels/newWriter ch "UTF-8"))
              r (BufferedReader. (Channels/newReader ch "UTF-8"))]
          (.write w (str (json/generate-string req) "\n"))
          (.flush w)
          (read-response r)))
      (finally
        (try (.close ch) (catch Throwable _ nil))))))

(defn- bb-executable
  "Path of the running Babashka executable, falling back to `bb`."
  []
  (or (try
        (let [cmd (slurp "/proc/self/cmdline")
              idx (str/index-of cmd "\u0000")
              s (if idx (subs cmd 0 idx) cmd)]
          (when-not (str/blank? s) s))
        (catch Throwable _ nil))
      (some-> (fs/which "bb") str)
      "bb"))

(defn- bb-launch-args
  "Arguments prefix (`--config <bb.edn>` or `-cp <cp>`) to launch a resident bb."
  []
  (let [cfg (System/getProperty "babashka.config")]
    (if (and cfg (not (str/blank? cfg)) (fs/regular-file? cfg))
      ["--config" cfg]
      ["-cp" (or (not-empty (System/getProperty "java.class.path")) "resources:bases/cli/src:bases/http/src:bases/mcp/src:components/action/src:components/analysis/src:components/anchoring/src:components/base/src:components/clojure/src:components/code-mode/src:components/code/src:components/declare/src:components/errors/src:components/graph/src:components/languages/src:components/links/src:components/markdown/src:components/models/src:components/notation/src:components/ops/src:components/out/src:components/pdf/src:components/pkg/src:components/ports/src:components/projection/src:components/query/src:components/rdf/src:components/scxml/src:components/session/src:components/support/src:components/trees/src:components/typing/src:components/views/src:components/yaml/src")])))

(defn- idle-ms-from
  "Resolves resident idle timeout in ms from `env` (`KIMUN_RESIDENT_IDLE_MS`)."
  [env]
  (if-let [v (not-empty (get env "KIMUN_RESIDENT_IDLE_MS"))]
    (or (try (let [n (Long/parseLong (str/trim v))] (when (pos? n) n))
             (catch Throwable _ nil))
        default-idle-ms)
    default-idle-ms))

(defn- spawn-resident!
  "Spawns a detached `kimun.cli.resident` process for `root`, closing all
   inherited file descriptors > 2 before `exec` so caller locks are never held."
  [root paths env]
  (fs/create-dirs (:dir paths))
  (let [bb (bb-executable)
        launch (bb-launch-args)
        idle-ms (idle-ms-from env)
        cmd (into ["sh" "-c"
                   "for fd in /proc/$$/fd/*; do n=${fd##*/}; case \"$n\" in ''|*[!0-9]*) ;; *) [ \"$n\" -gt 2 ] && eval \"exec ${n}>&-\" 2>/dev/null || true ;; esac; done; exec \"$@\""
                   "_"
                   bb]
                  (concat launch
                          ["-m" "kimun.cli.resident"
                           "--root" root
                           "--socket" (:socket paths)
                           "--lock" (:lock paths)
                           "--idle-ms" (str idle-ms)]))
        pb (ProcessBuilder. ^java.util.List cmd)]
    (.directory pb (File. (str root)))
    (.redirectInput pb (ProcessBuilder$Redirect/from (File. "/dev/null")))
    (.redirectOutput pb ProcessBuilder$Redirect/DISCARD)
    (.redirectError pb ProcessBuilder$Redirect/DISCARD)
    (let [pb-env (.environment pb)]
      (doseq [[k v] env]
        (when (and (string? k) (string? v))
          (.put pb-env k v))))
    (.start pb)))

(def stale-answer
  "The failure the CLI reports when the resident's answer cannot be trusted: it did not know the
   command (a resident started before the command existed still serves its own older code;
   `kimun graph cycles` answered `unknown subcommand` until the resident was restarted,
   2026-12-13), or the answer is its own project load failing rather than a verdict on `argv`.
   The command then runs locally, which is where the answer is right."
  "the resident is running older code and does not know this command, or it is answering with its own project load; `kimun resident stop` clears it")

(defn stale-usage-answer?
  "True when resident response `resp` is a usage failure that says the command is unknown: the
   `cli/usage` envelope with exit 6 whose rendered output names an unknown (sub)command. Usage
   comes from `argv` and the option specs only, never from the resident's session, so running
   the same `argv` locally is always at least as right as the forwarded answer."
  [resp]
  (boolean
   (and (= 6 (:exit resp))
        (string? (:output resp))
        (str/includes? (str (:output resp)) "unknown subcommand"))))

(def load-failure-types
  "Error types that come from the resident loading (or reloading) the project, never from
   `argv`: an R/A/B violation of the declarations under `kimun/`. A resident whose session state
   is stale or half-reloaded answers an unrelated command with one of these (2026-12-14:
   `models check` exited 3 `graph/bad-object-kind` through a descheduled resident and 0 with
   `KIMUN_NO_RESIDENT=1`). Running the same `argv` locally is again at least as right."
  #{"graph/bad-object-kind" "graph/undeclared-relation"})

(defn stale-load-answer?
  "True when resident response `resp` is a rejected answer (exit 3) whose rendered output carries
   one of `load-failure-types`: the resident is reporting its own project load, not this command."
  [resp]
  (boolean
   (and (= 3 (:exit resp))
        (string? (:output resp))
        (some #(str/includes? (str (:output resp)) %) load-failure-types))))

(defn stale-answer?
  "True when the resident's answer must not be trusted: it does not know the command
   (`stale-usage-answer?`) or it is reporting its own project load (`stale-load-answer?`)."
  [resp]
  (or (stale-usage-answer? resp) (stale-load-answer? resp)))

(defn resident-misses-group?
  "True when the resident's `ping` map carries its frozen `:groups` and the group `argv` names is
   one the local CLI knows (`local-groups`) but the resident does not: it started before that
   group existed, so forwarding would only cost a round trip and a stale answer. `argv` that is
   not a local group (an expression, a governed plugin) is never skipped, and a ping without
   `:groups` (an older resident) skips nothing."
  [ping argv local-groups]
  (let [rg (set (:groups ping))
        g (first argv)]
    (boolean
     (and (seq rg)
          (seq local-groups)
          (contains? (set local-groups) g)
          (not (contains? rg g))))))

(defn ensure-resident!
  "Ensures a resident process is listening at `(:socket paths)` for `root`,
   spawning one on demand and polling until ready. Returns the resident's `ping`
   map when ready, else nil."
  [root paths env]
  (let [ping (fn []
               (try
                 (let [resp (send-request (:socket paths) {:op "ping"})]
                   (when (true? (:ok resp)) resp))
                 (catch Throwable _ nil)))]
    (or (ping)
        (let [proc (spawn-resident! root paths env)
              deadline (+ (System/currentTimeMillis) 10000)]
          (loop []
            (or (ping)
                (cond
                  (>= (System/currentTimeMillis) deadline) nil
                  (not (.isAlive proc)) nil
                  :else (do (Thread/sleep 20) (recur)))))))))

(defn try-forward
  "Attempts to forward `argv` to the per-project resident. Returns
   `{:forwarded true :output str :err str :exit n :streamed bool}` or
   `{:forwarded false}` when not forwardable, or `{:forwarded false :failure msg}` when
   the resident or the transport failed (the caller then runs locally, and says so).
   `local-groups` (the CLI's own `groups` keys) lets a resident that does not list a group be
   skipped silently instead of answering for it."
  ([argv env cwd] (try-forward argv env cwd nil))
  ([argv env cwd local-groups]
   (if-not (forwardable? argv env)
     {:forwarded false}
     (try
       (let [root (project-root-fast argv cwd)
             paths (runtime-paths env root)
             ping (ensure-resident! root paths env)]
         (if-not ping
           {:forwarded false}
           (if (resident-misses-group? ping argv local-groups)
             {:forwarded false}
             (if-let [resp (send-request (:socket paths)
                                         {:op "run"
                                          :argv (vec argv)
                                          :env (into {} env)
                                          :cwd (str cwd)})]
               (cond
                 (not (contains? resp :exit)) {:forwarded false}
                 (stale-answer? resp) (throw (ex-info stale-answer {:resp resp}))
                 :else {:forwarded true
                        :output (:output resp)
                        :err (:err resp)
                        :exit (int (:exit resp))
                        :streamed (boolean (:streamed resp))})
               {:forwarded false}))))
      (catch Throwable t
        {:forwarded false
         :failure (or (ex-message t) (str (class t)))})))))
