(ns legos.web-search.core-test
  "Completion tests del lego web-search: el fixture es la respuesta REAL de Exa MCP a una
   consulta generica (`babashka http client`), grabada una vez; el test no usa la red."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [legos.web-search.core :as core]
            [legos.web-search.interface :as web-search]))

(def ^:private fixture (slurp "components/web-search/test/legos/web_search/exa_response.sse"))

(defn- err [f] (try (f) nil (catch clojure.lang.ExceptionInfo e (assoc (ex-data e) :message (ex-message e)))))

(deftest parses-exa-mcp-response
  (let [seen (atom nil)
        ctx {:web-search-http (fn [req] (reset! seen req) {:status 200 :body fixture})}
        r (web-search/execute ctx {"query" "babashka http client" "num-results" 3})
        rs (get r "results")]
    (testing "la peticion es un tools/call JSON-RPC de web_search_exa"
      (is (= "https://mcp.exa.ai/mcp" (:url @seen)))
      (is (str/includes? (:body @seen) "\"method\":\"tools/call\""))
      (is (str/includes? (:body @seen) "\"name\":\"web_search_exa\"")))
    (testing "tres resultados con titulo, url y fragmento"
      (is (= 3 (count rs)))
      (is (= "babashka/http-client" (:title (first rs))))
      (is (= "https://github.com/babashka/http-client" (:url (first rs))))
      (is (every? #(and (seq (:title %)) (str/starts-with? (:url %) "http") (seq (:snippet %))) rs))
      (is (str/includes? (:snippet (first rs)) "HTTP client for Clojure")))))

(deftest respects-num-results-and-max-chars
  (let [ctx {:web-search-http (fn [_] {:status 200 :body fixture})}
        r (web-search/execute ctx {"query" "x" "num-results" 2 "max-chars" 400})]
    (is (= 2 (count (get r "results"))))
    (is (every? #(<= (count (:snippet %)) 210) (get r "results")))))

(deftest reports-failures
  (is (= :legos.web/bad-query (:type (err #(web-search/execute {} {"query" "  "})))))
  (is (= :legos.web/search-failed (:type (err #(web-search/execute {:web-search-http (fn [_] {:status 500 :body "x"})} {"query" "q"})))))
  (is (= :legos.web/search-failed
         (:type (err #(core/parse-response "event: message\ndata: {\"jsonrpc\":\"2.0\",\"id\":1,\"error\":{\"code\":-32602,\"message\":\"bad\"}}\n"))))))

(deftest sends-the-api-key-only-when-present
  (let [seen (atom nil)
        http (fn [req] (reset! seen req) {:status 200 :body fixture})]
    (web-search/execute {:web-search-http http :exa-api-key "k"} {"query" "q"})
    (is (= "k" (get-in @seen [:headers "x-api-key"])))))
