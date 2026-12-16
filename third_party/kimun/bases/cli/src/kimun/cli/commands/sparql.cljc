(ns kimun.cli.commands.sparql
  "The `kimun sparql` command group: evaluates read-only SPARQL queries (SELECT,
   ASK, CONSTRUCT, DESCRIBE) over the project's TriG projection using
   `kimun.lib.rdf.sparql`."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kimun.cli.args :as cli-args]
            [kimun.out.interface.out :as out]
            [kimun.base.interface.err :as err]
            [kimun.ops.interface.plugins :as plugins]
            [kimun.ops.interface.workspace :as ws]))

(defn- parse-contexts
  "Parses `--context` string or sequence into a set of non-blank context strings, or nil."
  [ctx-opt]
  (when (some? ctx-opt)
    (let [raw (if (sequential? ctx-opt) ctx-opt (str/split (str ctx-opt) #","))
          xs (->> raw (map str/trim) (remove str/blank?) set)]
      (when (seq xs) xs))))

(defn- parse-limit
  "Parses optional `--limit` string/integer as a positive integer."
  [lim-opt]
  (when (some? lim-opt)
    (let [n (cond
              (integer? lim-opt) (long lim-opt)
              (string? lim-opt) (try (Long/parseLong (str/trim lim-opt)) (catch Exception _ nil))
              :else nil)]
      (when-not (and n (pos? n))
        (cli-args/usage! "sparql" "query" (str "invalid --limit " (pr-str lim-opt) "; expected positive integer") {:limit lim-opt}))
      n)))

(defn- read-query-text
  "Reads SPARQL query from `-f FILE` (`:file`) or positional tokens `[sub & args]`."
  [sub args opts cwd]
  (let [file-arg (or (:file opts) (:f opts))]
    (if (and (string? file-arg) (not (str/blank? file-arg)))
      (let [p (let [raw (fs/path file-arg)] (if (fs/absolute? raw) raw (fs/path cwd raw)))]
        (when-not (fs/regular-file? p)
          (err/raise :file/not-found (str "SPARQL query file not found: " file-arg) {:file file-arg}))
        (str/trim (slurp (str p))))
      (let [tokens (cond-> []
                     (some? sub) (conj sub)
                     (seq args) (into args))
            q (str/trim (str/join " " tokens))]
        (when (str/blank? q)
          (cli-args/usage! "sparql" "query" "`kimun sparql` needs a SPARQL query or -f FILE" {}))
        q))))

(def spec
  "Options of the `sparql` group (`-f`/`--file` lives in `kimun.ops.plugins/spec`)."
  {:limit {:ref "N" :desc "Maximum number of results (`sparql`, `graph data`) or paths (`graph cycles`)"}})

(defn dispatch
  "Runs `kimun sparql QUERY | -f FILE [--context C] [--limit N]` over a read-only project session."
  [sub args opts {:keys [cwd]}]
  (let [q (read-query-text sub args opts cwd)
        contexts (parse-contexts (:context opts))
        limit (parse-limit (:limit opts))
        sopts (cond-> {:read-only true :memory true}
                (:datalevin opts) (assoc :datalevin true :memory false)
                (:engine opts) (assoc :engine (:engine opts) :memory false)
                (:no-reading opts) (assoc :no-reading true))]
    (plugins/with-project-session cwd sopts
      (fn [{:keys [session]}]
        (let [res (ws/sparql session q (cond-> {}
                                         contexts (assoc :contexts contexts)
                                         limit (assoc :limit limit)))]
          (out/ok "sparql" {:data res}))))))
