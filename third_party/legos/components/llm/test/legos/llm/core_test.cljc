(ns legos.llm.core-test
  "Proveedores LLM con transporte stub: shape de request, extraccion de
   contenido y fallas cerradas sin clave ni con status de error."
  (:require [cheshire.core :as json]
            [clojure.test :refer [deftest is testing]]
            [legos.llm.core :as llm]))

(defn- stub-transport [cells response]
  (fn [req]
    (swap! cells conj req)
    response))

(deftest openrouter-request-and-content
  (let [cells (atom [])
        llm-fn (llm/make-openrouter-llm
                {:api-key "test-key" :model "some/model"
                 :transport (stub-transport
                             cells
                             {:status 200
                              :body (json/generate-string
                                     {"choices" [{"message" {"content" "hola"}}]})})})
        text (llm-fn "prompt" {:json-object true})]
    (is (= "hola" text))
    (let [req (first @cells)
          body (json/parse-string (:body req))]
      (is (= "https://openrouter.ai/api/v1/chat/completions" (:url req)))
      (is (= "Bearer test-key" (get-in req [:headers "Authorization"])))
      (is (= "some/model" (get body "model")))
      (is (= {"type" "json_object"} (get body "response_format"))))))

(deftest google-request-and-content
  (let [cells (atom [])
        llm-fn (llm/make-google-llm
                {:api-key "gkey" :model "gemini-test"
                 :transport (stub-transport
                             cells
                             {:status 200
                              :body (json/generate-string
                                     {"candidates" [{"content" {"parts" [{"text" "ho"} {"text" "la"}]}}]})})})
        text (llm-fn "prompt" {:json-object true})]
    (is (= "hola" text))
    (let [req (first @cells)
          body (json/parse-string (:body req))]
      (is (= "gkey" (get-in req [:headers "x-goog-api-key"])))
      (is (= "application/json" (get-in body ["generationConfig" "responseMimeType"]))))))

(deftest anthropic-request-and-content
  (let [cells (atom [])
        llm-fn (llm/make-anthropic-llm
                {:api-key "akey" :model "claude-test"
                 :transport (stub-transport
                             cells
                             {:status 200
                              :body (json/generate-string
                                     {"content" [{"type" "text" "text" "ho"}
                                                   {"type" "thinking" "thinking" "..."}
                                                   {"type" "text" "text" "la"}]})})})
        text (llm-fn "prompt" {:json-object true})]
    (is (= "hola" text))
    (let [req (first @cells)
          body (json/parse-string (:body req))]
      (is (= "https://api.anthropic.com/v1/messages" (:url req)))
      (is (= "akey" (get-in req [:headers "x-api-key"])))
      (is (= "2023-06-01" (get-in req [:headers "anthropic-version"])))
      (is (= "claude-test" (get body "model"))))))

(deftest openrouter-streaming-forwards-deltas-and-usage
  (let [deltas (atom [])
        sink (atom [])
        sse (str "data: {\"choices\":[{\"delta\":{\"content\":\"Ho\"}}]}\n"
                 "data: {\"choices\":[{\"delta\":{\"content\":\"la\"}}]}\n"
                 "data: {\"choices\":[],\"usage\":{\"prompt_tokens\":42,\"completion_tokens\":7}}\n"
                 "data: [DONE]\n")
        llm-fn (llm/make-openrouter-llm {:api-key "k" :model "google/gemini-3.8-flash"
                                       :on-delta (fn [t] (swap! deltas conj t))
                                       :transport (constantly {:status 200 :body sse})})
        text (binding [llm/*usage-sink* sink] (llm-fn "prompt" {}))]
    (is (= "Hola" text))
    (is (= ["Ho" "la"] @deltas))
    (is (= {:input 42 :output 7} (select-keys (first @sink) [:input :output])))))

(deftest google-streaming-forwards-deltas-and-usage
  (let [deltas (atom [])
        sink (atom [])
        urls (atom [])
        sse (str "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"Ho\"}]}}],\"usageMetadata\":{\"promptTokenCount\":42,\"candidatesTokenCount\":7}}\n"
                 "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"la\"}]}}]}\n")
        llm-fn (llm/make-google-llm {:api-key "k" :model "gemini-2.5-flash"
                                    :on-delta (fn [t] (swap! deltas conj t))
                                    :transport (fn [req] (swap! urls conj (:url req))
                                                 {:status 200 :body sse})})
        text (binding [llm/*usage-sink* sink] (llm-fn "prompt" {}))]
    (is (= "Hola" text))
    (is (= ["Ho" "la"] @deltas))
    (is (clojure.string/ends-with? (first @urls) ":streamGenerateContent?alt=sse"))
    (is (= {:input 42 :output 7} (select-keys (first @sink) [:input :output])))))

(deftest provider-errors-fail-closed
  (let [llm-fn (llm/make-openrouter-llm
                {:api-key "k" :model "m"
                 :transport (constantly {:status 429 :body "rate limited"})})]
    (is (= :legos.llm/provider-error
           (try (llm-fn "p" {})
                (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
                  (:type (ex-data e))))))))

(deftest missing-key-and-model-are-explicit
  (is (= :legos.llm/missing-key
         (try (llm/make-openrouter-llm {:api-key "" :model "m"})
              (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
                (:type (ex-data e))))))
  (is (= :legos.llm/missing-model
         (try (llm/make-google-llm {:api-key "k"})
              (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
                (:type (ex-data e)))))))

(deftest http-transport-retries-transient-statuses
  (let [calls (atom 0)
        sleeps (atom [])
        transport (llm/make-http-transport
                   {:max-retries 2 :base-delay-ms 100
                    :sleep-fn (fn [ms] (swap! sleeps conj ms))
                    :post-fn (fn [_ _]
                               (swap! calls inc)
                               (if (< @calls 3)
                                 {:status 500 :body "boom"}
                                 {:status 200 :body "ok"}))})
        res (transport {:url "https://example.invalid" :headers {} :body "{}"})]
    (is (= 200 (:status res)))
    (is (= 3 @calls))
    (is (= [100 200] @sleeps) "backoff exponencial")))

(deftest http-transport-does-not-retry-permanent-errors
  (let [calls (atom 0)
        transport (llm/make-http-transport
                   {:sleep-fn (fn [_])
                    :post-fn (fn [_ _] (swap! calls inc) {:status 401 :body "no"})})]
    (is (= 401 (:status (transport {:url "u" :headers {} :body "{}"}))))
    (is (= 1 @calls))))

(deftest anthropic-streaming-forwards-deltas-and-usage
  (let [deltas (atom [])
        sink (atom [])
        sse (str "data: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":42,\"cache_read_input_tokens\":3}}}\n"
                 "data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"Ho\"}}\n"
                 "data: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"la\"}}\n"
                 "data: {\"type\":\"message_delta\",\"usage\":{\"output_tokens\":7}}\n"
                 "data: [DONE]\n")
        llm-fn (llm/make-anthropic-llm {:api-key "k" :model "claude-sonnet-5"
                                       :on-delta (fn [t] (swap! deltas conj t))
                                       :transport (constantly {:status 200 :body sse})})
        text (binding [llm/*usage-sink* sink] (llm-fn "prompt" {}))]
    (is (= "Hola" text))
    (is (= ["Ho" "la"] @deltas))
    (is (= {:input 42 :output 7 :cache-read 3} (select-keys (first @sink) [:input :output :cache-read])))))

(deftest anthropic-always-streams-and-fails-on-a-stream-error
  ;; live: 8192-token answers outlived the 180 s timeout (headers-only) and were retried whole
  (let [cells (atom [])
        sse (str "event: message_start\ndata: {\"type\":\"message_start\",\"message\":{\"usage\":{\"input_tokens\":5}}}\n\n"
                 "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"ok\"}}\n\n")
        llm-fn (llm/make-anthropic-llm {:api-key "k" :model "claude-sonnet-5"
                                       :transport (stub-transport cells {:status 200 :body sse})})]
    (is (= "ok" (llm-fn "prompt" {})) "no on-delta needed to read a stream")
    (is (true? (get (json/parse-string (:body (first @cells))) "stream")) "the request always asks for a stream"))
  (let [sse "event: error\ndata: {\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"Overloaded\"}}\n\n"
        llm-fn (llm/make-anthropic-llm {:api-key "k" :model "claude-sonnet-5"
                                       :transport (constantly {:status 200 :body sse})})]
    (is (= :legos.llm/provider-error
           (try (llm-fn "prompt" {}) nil (catch clojure.lang.ExceptionInfo e (:type (ex-data e))))))))

(deftest anthropic-retries-an-overloaded-stream
  ;; with streaming an overload arrives as an `error` event inside a 200 (live: 15 failed
  ;; decisions in a row reading only "status 200"); it is retried, and a final failure says why
  (let [calls (atom 0) slept (atom [])
        overloaded "event: error\ndata: {\"type\":\"error\",\"error\":{\"type\":\"overloaded_error\",\"message\":\"Overloaded\"}}\n\n"
        ok "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"ok\"}}\n\n"
        mk (fn [bodies] (llm/make-anthropic-llm {:api-key "k" :model "claude-sonnet-5"
                                                 :sleep-fn (fn [ms] (swap! slept conj ms))
                                                 :transport (fn [_] (let [i (swap! calls inc)]
                                                                      {:status 200 :body (nth bodies (dec i))}))}))]
    (is (= "ok" ((mk [overloaded overloaded ok]) "p" {})))
    (is (= 3 @calls))
    (is (= [1000 2000] @slept))
    (reset! calls 0)
    (let [msg (try ((mk [overloaded overloaded overloaded]) "p" {}) nil
                   (catch clojure.lang.ExceptionInfo e (ex-message e)))]
      (is (re-find #"overloaded_error" (str msg)) "the final failure names the cause")
      (is (= 3 @calls)))))

(deftest anthropic-leaves-room-for-thinking-and-says-why-a-stream-was-empty
  ;; live: Claude 5 thinks by default; with max_tokens 8192 long turns ran out inside thinking
  (let [cells (atom [])
        ok "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"text_delta\",\"text\":\"ok\"}}\n\n"
        f (llm/make-anthropic-llm {:api-key "k" :model "claude-sonnet-5" :effort "medium"
                                   :transport (stub-transport cells {:status 200 :body ok})})]
    (f "p" {})
    (let [body (json/parse-string (:body (first @cells)))]
      (is (>= (get body "max_tokens") 32000) "room for adaptive thinking plus the answer")
      (is (= {"effort" "medium"} (get body "output_config")))))
  (let [only-thinking (str "event: content_block_delta\ndata: {\"type\":\"content_block_delta\",\"delta\":{\"type\":\"thinking_delta\",\"thinking\":\"\"}}\n\n"
                           "event: message_delta\ndata: {\"type\":\"message_delta\",\"delta\":{\"stop_reason\":\"max_tokens\"},\"usage\":{\"output_tokens\":8192}}\n\n")
        f (llm/make-anthropic-llm {:api-key "k" :model "claude-sonnet-5"
                                   :transport (constantly {:status 200 :body only-thinking})})
        msg (try (f "p" {}) nil (catch clojure.lang.ExceptionInfo e (ex-message e)))]
    (is (re-find #"stop_reason max_tokens" (str msg)))))


(deftest deepseek-request-usage-and-effort
  (let [cells (atom [])
        sink (atom [])
        llm-fn (llm/make-deepseek-llm
                {:api-key "ds-key" :model "deepseek-flash" :effort "medium"
                 :transport (stub-transport
                             cells
                             {:status 200
                              :body (json/generate-string
                                     {"choices" [{"message" {"content" "hola"}}]
                                      "usage" {"prompt_tokens" 10 "completion_tokens" 3
                                               "prompt_cache_hit_tokens" 4}})})})
        text (binding [llm/*usage-sink* sink] (llm-fn "prompt" {}))]
    (is (= "hola" text))
    (let [req (first @cells)
          body (json/parse-string (:body req))]
      (is (= "https://api.deepseek.com/chat/completions" (:url req)))
      (is (= "Bearer ds-key" (get-in req [:headers "Authorization"])))
      (is (= "deepseek-flash" (get body "model")))
      (testing "legos effort maps onto DeepSeek's reasoning_effort (none|low|high|max)"
        (is (= "high" (get body "reasoning_effort")))))
    (is (= {:provider :deepseek :model "deepseek-flash" :input 10 :output 3 :cache-read 4}
           (first @sink)))))

(deftest deepseek-fails-closed-without-key
  (is (= :legos.llm/missing-key
         (try (llm/make-deepseek-llm {:api-key "" :model "deepseek-flash"})
              nil
              (catch Exception e (:type (ex-data e)))))))

(deftest openrouter-caps-output-tokens
  (testing "without a cap OpenRouter reserves credit for the model maximum (402)"
    (let [cells (atom [])
          llm-fn (llm/make-openrouter-llm
                  {:api-key "k" :model "some/model"
                   :transport (stub-transport cells {:status 200
                                                     :body (json/generate-string
                                                            {"choices" [{"message" {"content" "x"}}]})})})]
      (llm-fn "p" {})
      (is (pos-int? (get (json/parse-string (:body (first @cells))) "max_tokens"))))))
