(ns kimun.mcp.extension
  "Process extensions of `kimun mcp` (owner, 2026-12-15: accepted, as a mechanism
   of the `mcp` base, apart from the ring-4 packages). An extension is itself an
   MCP server over stdio (JSON-RPC 2.0, one message per line): no new protocol.
   `kimun mcp --extension 'CMD ARGS'` starts it, sends `initialize` and
   `tools/list`, and mounts its tools next to kimun's; `tools/call` of one of
   them is forwarded to the process and its result returned as is.

   - `:read-only` of a mounted tool is the standard `readOnlyHint` annotation
     the extension declares (absent: false).
   - A tool whose name collides with one kimun already has is not mounted, and
     stderr says so; the rest of that extension's tools are.
   - An extension that does not start, or does not answer `initialize`/
     `tools/list` within the timeout, mounts nothing (stderr says why).
   - An extension that died or does not answer a call within the timeout makes
     that call a JSON-RPC error -32603 with `data {type mcp/extension-failed,
     extension CMD}`; the server keeps serving."
  (:require [babashka.process :as process]
            [cheshire.core :as json]
            [clojure.string :as str]))

(def default-timeout-ms
  "How long kimun waits for an extension's answer."
  30000)

(defn- warn! [& parts]
  (binding [*out* *err*] (println (apply str "kimun mcp: " parts))))

(defn- rpc!
  "Sends request `method`/`params` to the extension `ext` and returns its parsed
   answer map, or throws ex-info `:mcp/extension-failed` when the process is
   gone or does not answer within `:timeout-ms`. Serialized per extension."
  [ext method params]
  (locking (:lock ext)
    (let [{:keys [proc writer reader cmd timeout-ms next-id]} ext
          id (swap! next-id inc)
          fail (fn [why] (throw (ex-info (str "extension `" cmd "` " why)
                                         {:type :mcp/extension-failed :extension cmd})))]
      (when-not (process/alive? proc) (fail "is not running"))
      (try
        (.write ^java.io.Writer writer
                (str (json/generate-string {"jsonrpc" "2.0" "id" id "method" method
                                            "params" (or params {})})
                     "\n"))
        (.flush ^java.io.Writer writer)
        (catch Exception _ (fail "closed its input")))
      (let [answer (future
                     (loop []
                       (let [line (.readLine ^java.io.BufferedReader reader)]
                         (cond
                           (nil? line) ::eof
                           (str/blank? line) (recur)
                           :else (let [msg (try (json/parse-string line) (catch Exception _ nil))]
                                   ;; skip notifications and stale answers
                                   (if (and (map? msg) (= id (get msg "id"))) msg (recur)))))))
            r (deref answer timeout-ms ::timeout)]
        (cond
          (= ::timeout r) (do (future-cancel answer) (fail (str "did not answer `" method "` within " timeout-ms " ms")))
          (= ::eof r) (fail (str "exited before answering `" method "`"))
          :else r)))))

(defn start!
  "Starts the extension command `cmd` (a string, tokenized like a shell line),
   initializes it and lists its tools. Returns `{:ext … :tools [table entries]}`
   (entries carry `:extension`), or nil when it cannot be mounted (stderr
   says why). `existing` is the set of tool names it may not shadow."
  [cmd existing & {:keys [timeout-ms] :or {timeout-ms default-timeout-ms}}]
  (try
    (let [proc (process/process (process/tokenize cmd) {:err :inherit})
          ext {:cmd cmd :proc proc :timeout-ms timeout-ms :lock (Object.) :next-id (atom 0)
               :writer (java.io.OutputStreamWriter. ^java.io.OutputStream (:in proc) "UTF-8")
               :reader (java.io.BufferedReader. (java.io.InputStreamReader. ^java.io.InputStream (:out proc) "UTF-8"))}
          init (rpc! ext "initialize" {"protocolVersion" "2024-11-05" "capabilities" {}
                                       "clientInfo" {"name" "kimun" "version" "extension-host"}})]
      (when (contains? init "error")
        (throw (ex-info (str "extension `" cmd "` refused initialize: " (get-in init ["error" "message"]))
                        {:type :mcp/extension-failed :extension cmd})))
      (let [listed (get-in (rpc! ext "tools/list" {}) ["result" "tools"])
            entries (vec (for [t listed
                               :let [n (get t "name")]
                               :when (string? n)
                               :when (if (contains? existing n)
                                       (do (warn! "extension `" cmd "`: tool `" n "` collides with an existing tool; not mounted") false)
                                       true)]
                           {:name n
                            :description (str (get t "description" ""))
                            :inputSchema (or (get t "inputSchema") {"type" "object"})
                            :read-only (boolean (get-in t ["annotations" "readOnlyHint"]))
                            :extension ext}))]
        {:ext ext :tools entries}))
    (catch Exception e
      (warn! "extension `" cmd "` not mounted: " (ex-message e))
      nil)))

(defn call!
  "Forwards `tools/call` of tool `name` with `arguments` to extension `ext`:
   the extension's `result` map, or throws ex-info `:mcp/extension-failed`
   (process gone, timeout, or an error answer)."
  [ext name arguments]
  (let [r (rpc! ext "tools/call" {"name" name "arguments" (or arguments {})})]
    (if (contains? r "error")
      (throw (ex-info (str "extension `" (:cmd ext) "` answered an error: " (get-in r ["error" "message"]))
                      {:type :mcp/extension-failed :extension (:cmd ext)}))
      (get r "result"))))

(defn stop!
  "Stops every process of `exts` (`start!` answers)."
  [exts]
  (doseq [{:keys [ext]} exts]
    (try (process/destroy-tree (:proc ext)) (catch Exception _ nil))))
