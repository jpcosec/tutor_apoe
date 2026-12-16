(ns kimun.mcp.command
  "The `kimun mcp` group (docs/v2/06, section `mcp`): a Model Context Protocol server
   over stdio (`kimun.face.mcp`). It reads one JSON-RPC message per line from stdin
   and writes one line per answer to stdout; nothing else goes to stdout (the command's
   own output and anything a tool prints are sent to stderr). At end of input it returns
   normally, and the envelope is not printed (it is marked `:streamed`)."
  (:require [clojure.string :as str]
            [kimun.out.interface.out :as out]
            [kimun.ops.interface.plugins :as core-plugins]
            [kimun.mcp.extension :as extension]
            [kimun.mcp.mcp :as mcp]))

(def spec
  "Options of the `mcp` group: `--extension 'CMD ARGS'` (repeatable), an MCP server
   over stdio whose tools are mounted next to kimun's (`kimun.mcp.extension`)."
  {:extension {:ref "CMD" :desc "mcp: start CMD (an MCP server over stdio) and mount its tools; repeatable" :coerce [:string]}})

(defn serve!
  "Serves stdin to stdout until end of input. `run` is `kimun.cli.main/run`, `version` the
   product's; the tools run with the working directory and environment of `ctx`,
   augmented by governed plugin commands marked `:mcp` in `<cwd>/kimun/`."
  ([run version ctx] (serve! run version ctx {}))
  ([run version {:keys [env cwd]} opts]
   (let [stdout *out*
         stdin (java.io.BufferedReader. (java.io.InputStreamReader. System/in "UTF-8"))
         governed (core-plugins/governed-mcp-tools cwd)
         exts (reduce (fn [acc cmd]
                        (let [taken (into (set (map :name (concat mcp/tools governed)))
                                          (comp (mapcat :tools) (map :name)) acc)]
                          (if-let [e (binding [*out* *err*] (extension/start! cmd taken))]
                            (conj acc e)
                            acc)))
                      [] (:extension opts))
         ctx {:run run
              :env env
              :cwd cwd
              :version version
              :extra-tools (into (vec governed) (mapcat :tools) exts)}]
     (try
       (binding [*out* *err*]
         (loop []
           (when-let [line (.readLine stdin)]
             (when-not (str/blank? line)
               (when-let [response (mcp/handle-line line ctx)]
                 (.write ^java.io.Writer stdout (str response "\n"))
                 (.flush ^java.io.Writer stdout)))
             (recur))))
       (finally (extension/stop! exts)))
     (with-meta (out/ok "mcp" {:data {:stopped "end of input"}}) {:streamed true}))))

(defn dispatch
  "Runs `mcp` (no subcommand) with the injected `run` and `version`; a subcommand is `cli/usage`."
  [run version sub _args opts ctx]
  (if (nil? sub)
    (serve! run version ctx (or opts {}))
    (out/failure :cli/usage (str "`mcp` takes no subcommand, got `" sub "`")
                 {:group "mcp" :subcommand sub :known []} 6)))
