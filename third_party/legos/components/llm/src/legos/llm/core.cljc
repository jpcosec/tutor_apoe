(ns legos.llm.core
  "Proveedores LLM como `llm-fn` para los drivers de `legos.drivers`:
   `(fn [prompt {:keys [json-object]}] text)`.

   Proveedores google, openrouter y anthropic, con el
   transporte HTTP como seam inyectable (`:transport`) para que los tests
   corran sin red ni claves. El transporte por defecto usa
   `babashka.http-client`, builtin de bb."
  (:require [babashka.http-client :as http]
            [cheshire.core :as json]))

(def ^:dynamic *usage-sink*
  "When bound to an atom by the loop, every provider call conj's its usage
   `{:provider :model :input :output :cache-read :cache-write}` here so
   the turn can enforce token/cost budgets. Unbound = no accounting."
  nil)

(defn record-usage!
  "Records one call's usage into `*usage-sink*` when bound."
  [provider model usage]
  (when *usage-sink*
    (swap! *usage-sink* conj (assoc usage :provider provider :model model)))
  usage)

(defn make-http-transport
  "Builds the default HTTP transport with retry + timeouts (stolen from
   Pi's provider layer): POSTs `{:url :headers :body}`, retries transient
   statuses (429/5xx) with exponential backoff (`:base-delay-ms` doubling,
   `:max-retries` retries), and bounds each attempt with connect/request
   timeouts so a hung provider cannot hang a turn. `:sleep-fn` injectable
   for tests. Returns `{:status int :body string}` of the last attempt."
  [{:keys [max-retries base-delay-ms sleep-fn timeout-ms post-fn]
    :or {max-retries 2 base-delay-ms 250 timeout-ms 180000}}]
  (let [sleep-fn (or sleep-fn (fn [ms] (Thread/sleep ms)))
        post-fn (or post-fn (fn [url opts] (http/post url opts)))]
    (fn [{:keys [url headers body]}]
      (loop [attempt 0]
        (let [res (try (post-fn url {:headers headers :body body :as :string
                                     :throw false
                                     :connect-timeout timeout-ms
                                     :timeout timeout-ms})
                       (catch #?(:clj Throwable :cljs js/Error) e
                         (let [d (ex-data e)]
                           (if (number? (:status d))
                             {:status (:status d) :body (str (:body d))}
                             {:status 0 :body (str (ex-message e))
                              :timeout? (instance? java.net.http.HttpTimeoutException e)}))))
              status (:status res)]
          (if (and (or (:timeout? res) (= 429 status) (and (number? status) (>= status 500)))
                   (< attempt max-retries))
            (do (sleep-fn (* base-delay-ms (bit-shift-left 1 attempt)))
                (recur (inc attempt)))
            {:status status :body (:body res)}))))))

(def default-transport
  "The shared HTTP transport: `make-http-transport` with Pi-style retries."
  (make-http-transport {}))

(defn- parse-body
  "Provider body as a map: parses JSON strings, passes maps through."
  [body]
  (cond (map? body) body
        (string? body) (try (json/parse-string body)
                            (catch #?(:clj Exception :cljs js/Error) _ nil))
        :else nil))

(defn- sse-events
  "The parsed JSON events of an SSE `body` (its `data: ` lines, without `[DONE]` or unparseable ones)."
  [body]
  (for [line (clojure.string/split-lines (str body))
        :when (clojure.string/starts-with? line "data: ")
        :let [data (subs line 6)]
        :when (not= "[DONE]" data)
        :let [ev (try (json/parse-string data) (catch #?(:clj Exception :cljs js/Error) _ nil))]
        :when ev]
    ev))

(defn- provider-fail! [provider status body]
  (throw (ex-info (str provider " request failed with status " status
                       (when (seq (str body)) (str ": " (subs (str body) 0 (min 160 (count (str body)))))))
                  {:type :legos.llm/provider-error
                   :provider provider :status status
                   :body (subs (str body) 0 (min 400 (count (str body))))})))

(defn- require-key! [provider env-key value]
  (when (or (nil? value) (clojure.string/blank? (str value)))
    (throw (ex-info (str provider " API key missing (" env-key ")")
                    {:type :legos.llm/missing-key :provider provider :env env-key})))
  value)

(defn- make-chat-completions-llm
  "OpenAI-compatible chat-completions `llm-fn`, shared by OpenRouter and
   DeepSeek. `spec`: `:provider` keyword, `:url`, `:env-key`, `:extra`
   (opts -> payload fields to merge)."
  [{:keys [provider url env-key extra]} {:keys [api-key model transport on-delta] :as opts}]
  (let [pname (name provider)
        api-key (require-key! pname env-key (or api-key (System/getenv env-key)))]
    (when-not model
      (throw (ex-info (str pname " :model is required") {:type :legos.llm/missing-model})))
    (fn [prompt {:keys [json-object]}]
      (let [payload (cond-> (merge {:model model
                                    :messages [{:role "user" :content prompt}]}
                                   (when extra (extra opts)))
                      json-object (assoc :response_format {:type "json_object"})
                      on-delta (assoc :stream true :stream_options {:include_usage true}))
            res ((or transport default-transport)
                 {:url url
                  :headers {"Authorization" (str "Bearer " api-key)
                            "Content-Type" "application/json"}
                  :body (json/generate-string payload)})
            usage-of (fn [u] (cond-> {:input (get u "prompt_tokens")
                                      :output (get u "completion_tokens")}
                               (or (get u "prompt_cache_hit_tokens")
                                   (get-in u ["prompt_tokens_details" "cached_tokens"]))
                               (assoc :cache-read (or (get u "prompt_cache_hit_tokens")
                                                      (get-in u ["prompt_tokens_details" "cached_tokens"])))))]
        (when-not (= 200 (:status res))
          (provider-fail! pname (:status res) (:body res)))
        (if on-delta
          (let [usage (atom {})
                sb (StringBuilder.)]
            (doseq [ev (sse-events (:body res))]
              (when-let [txt (get-in ev ["choices" 0 "delta" "content"])]
                (.append sb txt) (on-delta txt))
              (when-let [u (get ev "usage")]
                (reset! usage (usage-of u))))
            (record-usage! provider model @usage)
            (let [text (str sb)]
              (if (seq text) text (provider-fail! pname 200 "empty stream"))))
          (let [body (parse-body (:body res))
                content (get-in body ["choices" 0 "message" "content"])]
            (record-usage! provider model (usage-of (get body "usage")))
            (if (string? content)
              content
              (provider-fail! pname 200 "empty content"))))))))

(def openrouter-max-output
  "Default output cap for OpenRouter: without `max_tokens` it reserves credit
   for the model's maximum output and answers 402 on small balances."
  32000)

(defn make-openrouter-llm
  "OpenRouter chat-completions `llm-fn`. `:api-key` defaults to
   `OPENROUTER_API_KEY`; `:model` is required; `:max-tokens` caps the output
   (default `openrouter-max-output`); `:transport` injectable."
  [opts]
  (make-chat-completions-llm
   {:provider :openrouter
    :url "https://openrouter.ai/api/v1/chat/completions"
    :env-key "OPENROUTER_API_KEY"
    :extra (fn [{:keys [max-tokens]}] {:max_tokens (or max-tokens openrouter-max-output)})}
   opts))

(def ^:private deepseek-effort
  "legos effort (Anthropic scale) -> DeepSeek `reasoning_effort` (none|low|high|max)."
  {"none" "none" "low" "low" "medium" "high" "high" "high" "xhigh" "max" "max" "max"})

(defn make-deepseek-llm
  "DeepSeek chat-completions `llm-fn` (OpenAI-compatible, api.deepseek.com).
   `:api-key` defaults to `DEEPSEEK_API_KEY`; `:model` is required
   (`deepseek-flash`, `deepseek-v4-pro`); `:effort` maps onto
   `reasoning_effort`; `:max-tokens` caps the output (API default when nil)."
  [opts]
  (make-chat-completions-llm
   {:provider :deepseek
    :url "https://api.deepseek.com/chat/completions"
    :env-key "DEEPSEEK_API_KEY"
    :extra (fn [{:keys [effort max-tokens]}]
             (cond-> {}
               effort (assoc :reasoning_effort (get deepseek-effort (name effort) "high"))
               max-tokens (assoc :max_tokens max-tokens)))}
   opts))

(defn make-google-llm
  "Google Gemini `llm-fn`. `:api-key` defaults to `GOOGLE_API_KEY` or
   `GEMINI_API_KEY`; `:model` is required; `:transport` injectable.
   With `:on-delta`, uses `streamGenerateContent?alt=sse` and forwards
   each chunk's text deltas live (parity with anthropic/openrouter)."
  [{:keys [api-key model transport on-delta]
    :or {transport default-transport}}]
  (let [key (or api-key (System/getenv "GOOGLE_API_KEY") (System/getenv "GEMINI_API_KEY"))]
    (require-key! "google" "GOOGLE_API_KEY" key)
    (when-not model
      (throw (ex-info "google :model is required" {:type :legos.llm/missing-model})))
    (fn [prompt {:keys [json-object]}]
      (let [payload (cond-> {:contents [{:role "user" :parts [{:text prompt}]}]
                             :generationConfig {:temperature 0.2 :maxOutputTokens 4096}}
                      json-object (assoc-in [:generationConfig :responseMimeType] "application/json"))
            res (transport {:url (str "https://generativelanguage.googleapis.com/v1beta/models/"
                                      model (if on-delta ":streamGenerateContent?alt=sse" ":generateContent"))
                            :headers {"x-goog-api-key" key
                                      "Content-Type" "application/json"}
                            :body (json/generate-string payload)})]
        (when-not (= 200 (:status res))
          (provider-fail! "google" (:status res) (:body res)))
        (if on-delta
          (let [usage (atom {})
                sb (StringBuilder.)]
            (doseq [line (clojure.string/split-lines (str (:body res)))
                    :when (clojure.string/starts-with? line "data: ")
                    :let [ev (try (json/parse-string (subs line 6)) (catch #?(:clj Exception :cljs js/Error) _ nil))]
                    :when ev]
              (doseq [part (get-in ev ["candidates" 0 "content" "parts"])
                      :when (get part "text")]
                (.append sb (get part "text")) (on-delta (get part "text")))
              (when-let [u (get ev "usageMetadata")]
                (swap! usage assoc :input (get u "promptTokenCount")
                       :output (get u "candidatesTokenCount")
                       :cache-read (get u "cachedContentTokenCount"))))
            (record-usage! :google model @usage)
            (let [text (str sb)]
              (if (seq text) text (provider-fail! "google" 200 "empty stream"))))
          (let [body (parse-body (:body res))
            parts (get-in body ["candidates" 0 "content" "parts"])
            content (apply str (keep #(get % "text") parts))]
        (when (= 200 (:status res))
          (record-usage! :google model
                         {:input (get-in body ["usageMetadata" "promptTokenCount"])
                          :output (get-in body ["usageMetadata" "candidatesTokenCount"])
                          :cache-read (get-in body ["usageMetadata" "cachedContentTokenCount"])}))
        (if (and (= 200 (:status res)) (seq parts))
          content
          (provider-fail! "google" (:status res) (:body res)))))))
))

(defn make-anthropic-llm
  "Anthropic Messages `llm-fn`. `:api-key` defaults to `ANTHROPIC_API_KEY`;
   `:model` required; `:transport` injectable. Anthropic has no JSON mode:
   the prompt already demands the exact object, so `:json-object` is a no-op
   here (the driver extracts and retries either way)."
  [{:keys [api-key model transport max-tokens on-delta stream-retries sleep-fn effort]
    ;; streamed, so a large max_tokens costs no timeout: Claude 5 models think by default
    ;; (adaptive) and the thinking counts against max_tokens (live: 8192 ran out in thinking
    ;; and left no text). `effort` (low..max) is output_config.effort, unset = model default
    :or {transport default-transport max-tokens 64000 stream-retries 2
         sleep-fn (fn [ms] (Thread/sleep (long ms)))}}]
  (require-key! "anthropic" "ANTHROPIC_API_KEY" (or api-key (System/getenv "ANTHROPIC_API_KEY")))
  (when-not model
    (throw (ex-info "anthropic :model is required" {:type :legos.llm/missing-model})))
  (let [once
  (fn [prompt _opts]
    (let [key (or api-key (System/getenv "ANTHROPIC_API_KEY"))
          ;; always streamed: a long answer (up to max-tokens) can take longer than the
          ;; transport timeout, which only waits for the response headers; streamed,
          ;; the headers arrive at once (live: 180 s timeouts retried whole)
          payload (cond-> {:model model
                           :max_tokens max-tokens
                           :stream true
                           :messages [{:role "user" :content prompt}]}
                    effort (assoc :output_config {:effort effort}))
          on-delta (or on-delta (fn [_]))
          res (transport {:url "https://api.anthropic.com/v1/messages"
                          :headers {"x-api-key" key
                                    "anthropic-version" "2023-06-01"
                                    "content-type" "application/json"}
                          :body (json/generate-string payload)})]
      (if-not (= 200 (:status res))
        (provider-fail! "anthropic" (:status res) (:body res))
        (if (re-find #"(?m)^data: " (str (:body res)))
          ;; streaming: SSE body, text deltas forwarded live, usage from
          ;; message_start/message_delta events; an `error` event fails the call.
          (let [usage (atom {})
                  sb (StringBuilder.)]
            (doseq [ev (sse-events (:body res))]
              (case (get ev "type")
                "message_start" (swap! usage merge {:input (get-in ev ["message" "usage" "input_tokens"])
                                                    :cache-read (get-in ev ["message" "usage" "cache_read_input_tokens"])})
                "content_block_delta" (let [txt (get-in ev ["delta" "text"])]
                                        (when txt (.append sb txt) (on-delta txt)))
                "message_delta" (swap! usage assoc :output (get-in ev ["usage" "output_tokens"])
                                       :stop-reason (get-in ev ["delta" "stop_reason"]))
                "error" (let [etype (get-in ev ["error" "type"])]
                          ;; overload arrives inside a 200 stream: the transport cannot retry it, we do
                          (throw (ex-info (str "anthropic request failed with status 200: stream " etype ": "
                                               (get-in ev ["error" "message"]))
                                          {:type :legos.llm/provider-error :provider "anthropic" :status 200
                                           :retryable (contains? #{"overloaded_error" "api_error"} etype)})))
                nil))
            (record-usage! :anthropic model @usage)
            (let [text (str sb)]
              (if (seq text)
                text
                (provider-fail! "anthropic" 200 (str "empty stream (stop_reason " (:stop-reason @usage)
                                                     ", output_tokens " (:output @usage) ")")))))
          (let [body (parse-body (:body res))
                text (apply str (keep #(when (= "text" (get % "type")) (get % "text"))
                                      (get body "content")))]
            (record-usage! :anthropic model
                           {:input (get-in body ["usage" "input_tokens"])
                            :output (get-in body ["usage" "output_tokens"])
                            :cache-read (get-in body ["usage" "cache_read_input_tokens"])
                            :cache-write (get-in body ["usage" "cache_creation_input_tokens"])})
            (if (seq text)
              text
              (provider-fail! "anthropic" 200 "empty content")))))))]
    (fn [prompt opts]
      (loop [attempt 0]
        (let [r (try {:ok (once prompt opts)}
                     (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
                       (if (and (:retryable (ex-data e)) (< attempt stream-retries))
                         {:retry true}
                         (throw e))))]
          (if (:retry r)
            (do (sleep-fn (* 1000 (inc attempt))) (recur (inc attempt)))
            (:ok r)))))))

(defn llm-fn-for
  "Builds the `llm-fn` for `provider` (`:openrouter` / `:google` /
   `:anthropic` / `:deepseek`) and `model`. Nil-valued opts are dropped so provider
   `:or` defaults (transport, max-tokens) actually apply."
  [provider model & [opts]]
  (let [opts (into {} (remove (fn [[_ v]] (nil? v))) (or opts {}))]
    (case provider
      :openrouter (make-openrouter-llm (assoc opts :model model))
      :google (make-google-llm (assoc opts :model model))
      :anthropic (make-anthropic-llm (assoc opts :model model))
      :deepseek (make-deepseek-llm (assoc opts :model model))
      (throw (ex-info (str "unknown LLM provider: " provider)
                      {:type :legos.llm/unknown-provider :provider provider})))))
