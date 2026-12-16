(ns legos.providers.core
  "Servicio de providers y modelos, robado de Pi (`model-runtime` +
   `models-store` + `auth-storage`): un catálogo de modelos por proveedor
   (ventana de contexto, costo por millón de tokens), resolución de
   proveedor para un modelo, y resolución de credenciales desde env o
   desde el `auth.json` de Pi —incluidas las referencias tipo shell
   `!$HOME/.pi/agent/bin/get-secret KEY` que Pi guarda en vez de la
   clave cruda.

   El catálogo es un subconjunto horneado de los datos que Pi mantiene
   en `models-store.json` (valores al 2026-12-13), suficiente para
   presupuestos y routing; no se lee el archivo en runtime."
  (:require [babashka.process :as process]
            [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [legos.llm.interface :as llm]))

(def catalog
  "Model catalog by provider: id -> {:context-window :cost-in :cost-out}
   (cost per 1M tokens, USD). `:estimated true` marks values not taken
   from Pi's models-store."
  {:anthropic {"claude-sonnet-5" {:context-window 1000000 :cost-in 2 :cost-out 10}
               "claude-opus-5" {:context-window 1000000 :cost-in 5 :cost-out 25}
               "claude-haiku-4-5" {:context-window 200000 :cost-in 1 :cost-out 5}
               "claude-opus-4-5" {:context-window 200000 :cost-in 5 :cost-out 25}}
   :openrouter {"google/gemini-3.8-flash" {:context-window 1048576 :cost-in 0.75 :cost-out 3.75}
                "openai/gpt-4o-mini" {:context-window 128000 :cost-in 0.15 :cost-out 0.6}}
   :google {"gemini-2.5-flash" {:context-window 1048576 :cost-in 0.3 :cost-out 2.5 :estimated true}
            "gemini-2.5-pro" {:context-window 1048576 :cost-in 1.25 :cost-out 10 :estimated true}}
   ;; api-docs.deepseek.com/quick_start/pricing (2026-12-15): peak rates
   ;; (cache miss); off-peak hours bill half. Context 1M per the pricing table.
   :deepseek {"deepseek-flash" {:context-window 1000000 :cost-in 0.3 :cost-out 1.2 :estimated true}
              "deepseek-v4-pro" {:context-window 1000000 :cost-in 1.32 :cost-out 3.96 :estimated true}}})

(def provider-env-keys
  "Env var names consulted per provider, in order."
  {:anthropic ["ANTHROPIC_API_KEY"]
   :openrouter ["OPENROUTER_API_KEY"]
   :google ["GOOGLE_API_KEY" "GEMINI_API_KEY"]
   :deepseek ["DEEPSEEK_API_KEY"]})

(defn model-info
  "Catalog entry for `model` under `provider`, or nil."
  [provider model]
  (get-in catalog [provider model]))

(defn providers-for-model
  "Providers whose catalog contains `model`, in catalog order."
  [model]
  (vec (filter #(contains? (get catalog %) model) (keys catalog))))

(defn resolve-provider
  "Resolves the provider for `model`: explicit `:provider` wins, then
   catalog hits, then id heuristics (`claude-*` anthropic, `gemini-*`
   google, `deepseek-*` deepseek, `owner/name` openrouter)."
  [model & [{:keys [provider]}]]
  (or provider
      (when-let [[p] (providers-for-model model)] p)
      (cond
        (str/starts-with? model "claude-") :anthropic
        (str/starts-with? model "gemini-") :google
        (str/starts-with? model "deepseek-") :deepseek
        (str/includes? model "/") :openrouter
        :else (throw (ex-info (str "cannot resolve provider for model: " model)
                              {:type :legos.providers/unknown-model :model model})))))

(defn context-window
  "Catalog context window for provider+model; `default` when unknown."
  [provider model & [default]]
  (or (:context-window (model-info provider model)) default 200000))

(defn estimate-cost
  "USD estimate for `usage` {:input n :output n} of provider+model from
   catalog prices; nil when the model is not catalogued."
  [provider model {:keys [input output]}]
  (when-let [{:keys [cost-in cost-out]} (model-info provider model)]
    (+ (* (/ (or input 0) 1000000.0) cost-in)
       (* (/ (or output 0) 1000000.0) cost-out))))

(defn resolve-secret
  "Resolves a stored secret value: literal strings pass through, `$VAR`
   reads the environment, and Pi-style `!command args` runs a shell
   command (with `$HOME`/env expansion) and returns its trimmed stdout.
   Returns nil when resolution fails —callers treat that as missing."
  [v]
  (cond
    (nil? v) nil
    (str/starts-with? v "!") (let [cmd (-> v
                                           (subs 1)
                                           (str/replace "$HOME" (System/getProperty "user.home"))
                                           (str/replace (re-pattern "\\$([A-Z_][A-Z0-9_]*)")
                                                      (fn [[_ name]] (or (System/getenv name) ""))))]
                               (try (let [out (:out (process/shell {:out :string :err :string} cmd))]
                                      (when-not (str/blank? (str out)) (str/trim (str out))))
                                    (catch #?(:clj Exception :cljs js/Error) _ nil)))
    (str/starts-with? v "$") (System/getenv (subs v 1))
    :else v))

(defn- pi-auth-entry [provider auth-file]
  (try
    (let [f (io/file (or auth-file (str (System/getProperty "user.home") "/.pi/agent/auth.json")))]
      (when (.exists f)
        (get (json/parse-string (slurp f)) (name provider))))
    (catch #?(:clj Exception :cljs js/Error) _ nil)))

(defn- env-file-value
  "Value of `env-key` in a dotenv file (`:env-file` opt, default `.env`
   searched upward from cwd to the git root), quotes stripped. Nil when
   the file or key is absent."
  [env-key env-file]
  (let [start (if env-file
                [(io/file env-file)]
                (let [cwd (try (.toFile (java.nio.file.Paths/get "" (into-array String [])))
                               (catch #?(:clj Throwable :cljs js/Error) _ nil))]
                  (loop [dir (some-> cwd .getAbsoluteFile)]
                    (cond
                      (nil? dir) []
                      (.exists (io/file dir ".env")) [(io/file dir ".env")]
                      (.exists (io/file dir ".git")) [(io/file dir ".env")]
                      :else (recur (.getParentFile dir))))))]
    (some (fn [f]
            (when (and f (.exists f))
              (some (fn [line]
                      (let [[k v] (clojure.string/split line #"=" 2)]
                        (when (and k v (= env-key (clojure.string/trim k)))
                          (let [v (clojure.string/trim v)]
                            (if (and (>= (count v) 2)
                                     (clojure.string/starts-with? v "\"")
                                     (clojure.string/ends-with? v "\""))
                              (subs v 1 (dec (count v)))
                              v)))))
                    (clojure.string/split-lines (slurp f)))))
          start)))

(defn api-key-for
  "The API key for `provider`, in precedence order: process environment
   (see `provider-env-keys`), then the project `.env` file (`:env-file`
   opt, default searched upward from cwd), then the Pi `auth.json`
   entry (`:auth-file` opt). Values pass through `resolve-secret`.
   Nil when nowhere."
  [provider & [{:keys [auth-file env-file]}]]
  (or (some #(resolve-secret (System/getenv %)) (get provider-env-keys provider))
      (some #(resolve-secret (env-file-value % env-file)) (get provider-env-keys provider))
      (let [entry (pi-auth-entry provider auth-file)]
        (when entry
          (resolve-secret (or (get entry "key") (get entry "apiKey") (get entry "access")
                              (:key entry) (:apiKey entry) (:access entry)))))))

(defn llm-fn-for-model
  "The provider-service entry point: model id (+ optional `:provider`,
   `:transport`, `:on-delta`) -> `llm-fn` with credentials resolved from
   env/auth storage. Unknown model/provider fails explicit."
  [model & [{:keys [provider transport on-delta auth-file effort] :as opts}]]
  (let [provider (resolve-provider model opts)
        api-key (api-key-for provider {:auth-file auth-file})]
    (when-not api-key
      (throw (ex-info (str "no API key for provider " provider
                           " (env " (str/join "|" (get provider-env-keys provider))
                           " or Pi auth.json)")
                      {:type :legos.providers/missing-key :provider provider})))
    (llm/llm-fn-for provider model {:api-key api-key
                                    :transport transport
                                    :on-delta on-delta
                                    ;; Anthropic output_config.effort (low..max); nil = model default
                                    :effort effort})))
