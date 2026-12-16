(ns kimun.cli.repl
  "Ring 4 stateful S-expression REPL command (`kimun repl`): opens a live
   `kimun.ops.plugins/open-project-session` (backed by Datalevin when
   available or Ring 0 Datalog in memory), reads Clojure forms from `*in*` until
   EOF or `:quit`/`(quit)`/`(exit)`, evaluates each expression persistently
   against the evolving session DB, and emits one response line per form."
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [kimun.out.interface.out :as out]
            [kimun.ops.interface.plugins :as core-plugins]
            [kimun.ops.interface.workspace :as ws]
            [sci.core :as sci]))

(def spec
  "CLI option spec for `kimun repl` (delegates shared flags to `core-plugins/spec`)."
  {})

(defn- quit-form?
  "True when `form` asks the REPL loop to exit (`:quit`, `(quit)`, `:exit`, `(exit)`)."
  [form]
  (or (= :quit form)
      (= :exit form)
      (= 'quit form)
      (= 'exit form)
      (and (seq? form) (#{'quit 'exit} (first form)))))

(defn- format-line
  "Serializes a single REPL evaluation `envelope` onto one output line."
  [envelope fmt]
  (case fmt
    "edn"  (pr-str envelope)
    "text" (if (:ok envelope)
             (pr-str (get-in envelope [:data :value]))
             (str "✗ " (get-in envelope [:error :type]) ": " (get-in envelope [:error :message])))
    (json/generate-string envelope)))

(defn start
  "Runs the stateful S-expression REPL loop over `*in*`, returning a `:streamed`
   summary envelope at EOF or quit."
  [_args opts {:keys [cwd]}]
  (let [fmt (or (:format opts) "json")]
    (core-plugins/with-project-session cwd opts
      (fn [{:keys [root session]}]
        (let [rdr (sci/reader *in*)
              eof (Object.)
              sci-ctx (:ctx session)
              backend (core-plugins/session-backend session)
              evaluated (atom 0)]
          (loop []
            (let [form (try
                         {:ok true :form (sci/parse-next sci-ctx rdr {:eof eof})}
                         (catch Throwable e
                           {:ok false :error e}))]
              (cond
                (and (:ok form) (identical? (:form form) eof))
                nil

                (not (:ok form))
                (let [ex (:error form)
                      env-err (out/failure :session/syntax (or (ex-message ex) (str (class ex))) (or (ex-data ex) {}) 3)]
                  (println (format-line env-err fmt))
                  (flush)
                  (when-not (str/includes? (str/lower-case (or (ex-message ex) "")) "eof")
                    (recur)))

                (quit-form? (:form form))
                nil

                :else
                (do
                  (let [env-res (try
                                  (let [{:keys [value summary]} (ws/eval-in-session session (:form form))]
                                    (swap! evaluated inc)
                                    (out/ok "repl"
                                            {:data {:root (str root)
                                                    :backend backend
                                                    :value (core-plugins/safe-data value)
                                                    :summary summary}}))
                                  (catch clojure.lang.ExceptionInfo ex
                                    (out/failure (or (:type (ex-data ex)) :session/eval)
                                                 (ex-message ex)
                                                 (dissoc (or (ex-data ex) {}) :type)
                                                 3))
                                  (catch Throwable t
                                    (out/failure :session/eval (or (ex-message t) (str (class t))) {} 3)))]
                    (println (format-line env-res fmt))
                    (flush))
                  (recur)))))
          (with-meta
            (out/ok "repl"
                    {:data {:root (str root)
                            :backend backend
                            :evaluated @evaluated
                            :summary (ws/summary session)}})
            {:streamed true}))))))

(defn dispatch
  "Dispatches `kimun repl [start]`."
  [sub args opts ctx]
  (if (or (nil? sub) (= "start" sub))
    (start (vec args) opts ctx)
    (out/failure :cli/usage
                 (str "unknown subcommand `repl " sub "`; expected: start")
                 {:group "repl" :subcommand sub :known ["start"]}
                 6)))
