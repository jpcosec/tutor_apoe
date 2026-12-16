(ns legos.web-search.core
  "El lego `web.search` {query, num-results?=8, max-chars?=10000}: busca en la web
   con la herramienta `web_search_exa` del servidor MCP de Exa
   (`https://mcp.exa.ai/mcp`, JSON-RPC `tools/call`, sin clave; si existe
   `EXA_API_KEY` en el entorno se manda como `x-api-key`). Devuelve
   `results [{title url snippet}]`. No cambia el mundo (efecto `none`).

   El formato de la respuesta se leyo de una llamada real (fixture
   `exa_response.sse` en el test): un evento SSE `message` cuyo `data` es el
   JSON-RPC con `result.content[0].text`, un bloque de texto con una entrada por
   resultado (`Title:`, `URL:`, `Published:`, `Author:`, `Highlights:`) separadas
   por `---`. El transporte es inyectable (`:web-search-http` en el ctx)."
  (:require [babashka.http-client :as http]
            [cheshire.core :as json]
            [clojure.string :as str]
            [legos.kit.interface :as kit]))

(def ^:private endpoint "https://mcp.exa.ai/mcp")

(defn default-http
  "POST `{:url :headers :body}`; returns `{:status :body}` (never throws on HTTP status)."
  [{:keys [url headers body]}]
  (let [r (http/post url {:headers headers :body body :throw false :as :string :timeout 30000})]
    {:status (:status r) :body (:body r)}))

(defn request-body
  "The JSON-RPC `tools/call` of `web_search_exa` for `query`."
  [query num-results]
  (json/generate-string {:jsonrpc "2.0" :id 1 :method "tools/call"
                         :params {:name "web_search_exa"
                                  :arguments {:query query :numResults num-results}}}))

(defn- rpc-json
  "The JSON-RPC message in `body`: the last `data:` line of an SSE stream, or the body as JSON."
  [body]
  (let [body (str body)
        datas (keep #(when (str/starts-with? % "data:") (str/trim (subs % 5))) (str/split-lines body))
        text (if (seq datas) (last datas) (str/trim body))]
    (try (json/parse-string text true) (catch Exception _ nil))))

(defn- parse-entry [block]
  (let [field (fn [k] (some-> (re-find (re-pattern (str "(?m)^" k ": (.*)$")) block) second str/trim))
        snippet (some-> (re-find #"(?s)(?m)^Highlights:\n?(.*)\z" block) second str/trim)]
    (when-let [u (field "URL")]
      {:title (or (field "Title") u) :url u :snippet (or snippet "")})))

(defn parse-response
  "Results `[{:title :url :snippet}]` from the HTTP `body` of an Exa MCP `tools/call`.
   Raises `:legos.web/search-failed` for JSON-RPC errors and tool errors."
  [body]
  (let [msg (rpc-json body)
        text (some->> (get-in msg [:result :content]) (keep :text) seq (str/join "\n\n---\n\n"))]
    (cond
      (nil? msg) (kit/fail! :legos.web/search-failed "web.search: unreadable response from the search server" {})
      (:error msg) (kit/fail! :legos.web/search-failed (str "web.search: " (get-in msg [:error :message])) {})
      (get-in msg [:result :isError]) (kit/fail! :legos.web/search-failed (str "web.search: " (str/trim (str text))) {})
      :else (vec (keep parse-entry (str/split (str text) #"\n\n---\n\n"))))))

(defn execute
  "Searches the web; returns `{\"results\" [{title url snippet}]}`."
  [ctx inputs]
  (let [query (str/trim (str (kit/getk inputs "query")))
        _ (when (str/blank? query) (kit/fail! :legos.web/bad-query "web.search needs a query" {}))
        n (-> (kit/num-input inputs "num-results" 8) (max 1) (min 25))
        max-chars (max 200 (kit/num-input inputs "max-chars" 10000))
        key (or (:exa-api-key ctx) (System/getenv "EXA_API_KEY"))
        r ((or (:web-search-http ctx) default-http)
           {:url endpoint
            :headers (cond-> {"Content-Type" "application/json"
                              "Accept" "application/json, text/event-stream"}
                       (not (str/blank? key)) (assoc "x-api-key" key))
            :body (request-body query n)})]
    (when-not (<= 200 (:status r) 299)
      (kit/fail! :legos.web/search-failed (str "web.search: the search server answered " (:status r)) {:status (:status r)}))
    (let [per (max 100 (quot max-chars (max 1 n)))]
      {"results" (mapv (fn [x] (update x :snippet #(if (> (count %) per) (str (subs % 0 per) " …") %)))
                       (take n (parse-response (:body r))))})))
