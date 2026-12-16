(ns kimun.rdf.process
  "`kimun.lib.rdf.engine/SemanticEngine` over the long-lived Python process of
   `adapters/semantic/` (`python -m kimun_semantic`): one JSON request per line
   on its stdin, one JSON answer per line on its stdout, in order; nothing
   listens on a port.

   The process starts the first time it is used and is reused by the whole bb
   process (one per process, behind a lock); a shutdown hook stops it. The
   interpreter is `$KIMUN_SEMANTIC_PYTHON`, else `<repo>/adapters/semantic/.venv/bin/python`
   (`bb semantic-env` creates it); when it is not there every call raises
   `:semantic/unavailable` with the path looked at and the command that creates
   it. Every request has a timeout (`:timeout-ms`, 60 s by default): past it the
   process is stopped and the call raises `:semantic/timeout`. A process found
   dead raises `:semantic/process-died` and the next call starts a new one. An
   error of the Python side is `:semantic/<type>` with `:message` and `:line`."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [cheshire.core :as json]
            [clojure.java.io :as io]
            [kimun.base.interface.err :as err]
            [kimun.rdf.engine :as engine]))

(def default-timeout-ms
  "Milliseconds a request waits for its answer unless `:timeout-ms` says otherwise."
  60000)

(def ^:private lock
  "Serializes the requests of the whole bb process to its one Python process."
  (Object.))

(def ^:private state
  "The running process `{:proc :writer :reader :python}`, or nil."
  (atom nil))

(def ^:private hook-installed
  "True once the shutdown hook that stops the process is installed."
  (atom false))

(def ^:private next-id
  "The id of the last request sent."
  (atom 0))

(defn repo-root
  "The root of the kimun checkout this namespace was loaded from (where
   `adapters/semantic/` lives), else the working directory."
  []
  (or (when-let [u (io/resource "kimun/rdf/process.cljc")]
        (when (= "file" (.getProtocol u))
          (let [f (fs/path (.getPath u))]
            (some (fn [dir]
                    (when (fs/exists? (fs/path dir "adapters" "semantic")) (str dir)))
                  (iterate fs/parent (fs/parent f))))))
      (System/getProperty "user.dir")))

(defn adapter-dir
  "The directory of the Python package `kimun_semantic`."
  []
  (str (fs/path (repo-root) "adapters" "semantic")))

(defn python-path
  "The interpreter the adapter runs with: `$KIMUN_SEMANTIC_PYTHON`, else the
   venv of `adapter-dir`."
  []
  (or (not-empty (System/getenv "KIMUN_SEMANTIC_PYTHON"))
      (str (fs/path (adapter-dir) ".venv" "bin" "python"))))

(defn- stop!
  "Stops the running process, if any, and forgets it."
  []
  (when-let [{:keys [proc writer]} @state]
    (reset! state nil)
    (err/rescue-any (fn [_] nil) (.close ^java.io.Writer writer))
    (err/rescue-any (fn [_] nil) (p/destroy-tree proc)))
  nil)

(defn- start!
  "Starts the Python process and returns its state; raises
   `:semantic/unavailable` when the interpreter or the package is missing."
  []
  (let [python (python-path)
        dir (adapter-dir)]
    (when-not (and (fs/exists? python) (fs/exists? (fs/path dir "kimun_semantic")))
      (err/raise :semantic/unavailable
                 (str "the semantic adapter is not installed: no interpreter at " python
                      "; create it with `bb semantic-env`")
                 {:python python :adapter dir :create "bb semantic-env"}))
    (when (compare-and-set! hook-installed false true)
      (.addShutdownHook (Runtime/getRuntime) (Thread. ^Runnable (fn [] (locking lock (stop!))))))
    (let [proc (p/process {:dir dir
                           :err :inherit
                           :extra-env {"PYTHONIOENCODING" "utf-8" "PYTHONPATH" dir}}
                          python "-m" "kimun_semantic")
          s {:proc proc
             :python python
             :writer (io/writer (:in proc) :encoding "UTF-8")
             :reader (io/reader (:out proc) :encoding "UTF-8")}]
      (reset! state s)
      s)))

(defn- died!
  "Forgets the dead process and raises `:semantic/process-died`."
  [op python]
  (stop!)
  (err/raise :semantic/process-died
             (str "the semantic adapter process died during `" op "`; the next call starts it again")
             {:op op :python python}))

(defn- read-answer
  "The answer with id `id` read from `reader`, skipping stale ones; nil at EOF."
  [^java.io.BufferedReader reader id]
  (loop []
    (when-let [line (.readLine reader)]
      (let [m (json/parse-string line true)]
        (if (= id (:id m)) m (recur))))))

(defn request!
  "Sends `op` with `args` to the process (starting it when needed) and returns
   the `result` of its answer; raises `:semantic/*`. `opts`: `:timeout-ms`."
  ([op args] (request! op args {}))
  ([op args {:keys [timeout-ms] :or {timeout-ms default-timeout-ms}}]
   (locking lock
     (let [{:keys [proc writer reader python]} (or @state (start!))
           id (swap! next-id inc)]
       (when-not (p/alive? proc) (died! op python))
       (when (= ::broken (err/rescue-any (fn [_] ::broken)
                                         (.write ^java.io.Writer writer
                                                 (str (json/generate-string {:id id :op op :args args}) "\n"))
                                         (.flush ^java.io.Writer writer)))
         (died! op python))
       (let [f (future (err/rescue-any (fn [_] nil) (read-answer reader id)))
             answer (deref f timeout-ms ::timeout)]
         (cond
           (= ::timeout answer)
           (do (stop!)
               (err/raise :semantic/timeout
                          (str "the semantic adapter did not answer `" op "` in " timeout-ms " ms; it was stopped")
                          {:op op :timeout-ms timeout-ms}))

           (nil? answer) (died! op python)

           (:ok answer) (:result answer)

           :else
           (let [{:keys [type message line]} (:error answer)]
             (err/raise (keyword "semantic" (str type))
                        (str "semantic adapter, " op ": " message)
                        {:op op :message message :line line}))))))))

(defn running-pid
  "The pid of the running process, or nil."
  []
  (some-> @state :proc :proc (.pid)))

(defn kill!
  "Kills the running process without forgetting it, as a crash would (for tests)."
  []
  (when-let [{:keys [proc]} @state]
    (p/destroy-tree proc)
    (.waitFor ^Process (:proc proc) 5 java.util.concurrent.TimeUnit/SECONDS))
  nil)

(defrecord ProcessEngine [opts]
  engine/SemanticEngine
  (health [_] (request! "health" {} opts))
  (parse [_ text fmt] (request! "parse" {:text text :format (name fmt)} opts))
  (serialize [_ text from to] (request! "serialize" {:text text :from (name from) :to (name to)} opts))
  (isomorphic [_ a b]
    (let [side (fn [{:keys [text format]}] {:text text :format (name format)})
          r (request! "isomorphic" {:a (side a) :b (side b)} opts)]
      {:isomorphic (:isomorphic r) :only-a (vec (:only_a r)) :only-b (vec (:only_b r))}))
  (triples [_ text fmt]
    (let [r (request! "triples" {:text text :format (name fmt)} opts)]
      {:triples (vec (:triples r))}))
  (sparql [_ data query]
    (request! "sparql"
              {:data {:text (:text data) :format (name (:format data))}
               :query query}
              opts))
  (reason [_ data profile]
    (request! "reason" {:text (:text data) :format (name (:format data)) :profile (name (or profile :owlrl))} opts))
  (validate [_ data shapes]
    (let [side (fn [{:keys [text format]}] {:text text :format (name format)})]
      (request! "validate" {:data (side data) :shapes (side shapes)} opts)))
  (close [_] (locking lock (stop!))))

(defn engine
  "The `SemanticEngine` over the shared process; `opts` `{:timeout-ms n}`."
  ([] (engine {}))
  ([opts] (->ProcessEngine opts)))
