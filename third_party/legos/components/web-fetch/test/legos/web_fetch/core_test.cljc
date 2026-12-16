(ns legos.web-fetch.core-test
  "Completion tests del lego web-fetch: sin red (transporte y DNS inyectados)."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [legos.web-fetch.interface :as web-fetch]))

(def ^:private page
  (str "<html><head><title>Example Domain</title><style>p{color:red}</style>"
       "<script>alert('x')</script></head><body><h1>Example Domain</h1>"
       "<p>This domain is for <a href=\"https://iana.org\">use</a> in examples.</p></body></html>"))

(defn- fake-http
  "A transport serving `routes` (url -> response map), counting its calls in `calls`."
  [routes calls]
  (fn [{:keys [url]}]
    (swap! calls conj url)
    (or (get routes url) {:status 404 :headers {"content-type" "text/plain"} :body (.getBytes "nope" "UTF-8")})))

(defn- html-resp [s] {:status 200 :headers {"content-type" "text/html; charset=utf-8"} :body (.getBytes ^String s "UTF-8")})

(defn- fake-resolve
  "A DNS stub: IP literals resolve to themselves, `table` names to its addresses, the rest to a public one."
  [table]
  (fn [host]
    (cond (or (re-matches #"\d+\.\d+\.\d+\.\d+" host) (str/includes? host ":")) (list (java.net.InetAddress/getByName host))
          (get table host) (get table host)
          :else (list (java.net.InetAddress/getByName "93.184.216.34")))))

(defn- err [f] (try (f) nil (catch clojure.lang.ExceptionInfo e (assoc (ex-data e) :message (ex-message e)))))

(defn- tmp-ctx [routes calls & {:as more}]
  (merge {:web-http (fake-http routes calls)
          :web-resolve (fake-resolve {})
          :web-cache-dir (str (fs/create-temp-dir {:prefix "web-cache-"}))
          :execution-id "run-web"}
         more))

(deftest fetches-converts-and-guards
  (testing "html a markdown: sin script ni style, con el enlace"
    (let [calls (atom [])
          ctx (tmp-ctx {"https://example.com/" (html-resp page)} calls)
          r (web-fetch/execute ctx {"url" "https://example.com/"})]
      (is (= 200 (get r "status")))
      (is (str/includes? (get r "content") "Example Domain"))
      (is (str/includes? (get r "content") "[use](https://iana.org)"))
      (is (not (str/includes? (get r "content") "alert")))
      (is (not (str/includes? (get r "content") "color:red")))
      (is (str/starts-with? (get r "content-type") "text/html"))
      (fs/delete-tree (:web-cache-dir ctx))))
  (testing "texto y crudo"
    (let [calls (atom [])
          ctx (tmp-ctx {"https://example.com/" (html-resp page)} calls)]
      (is (not (str/includes? (get (web-fetch/execute ctx {"url" "https://example.com/" "format" "text"}) "content") "<h1>")))
      (is (str/includes? (get (web-fetch/execute ctx {"url" "https://example.com/" "format" "raw"}) "content") "<h1>"))
      (fs/delete-tree (:web-cache-dir ctx))))
  (testing "SSRF: loopback, red privada, localhost y link-local no se conectan"
    (doseq [u ["http://127.0.0.1/" "http://10.0.0.1/x" "http://localhost:8080/" "http://192.168.1.5/"
               "http://169.254.169.254/latest/meta-data" "http://[::1]/" "http://printer.local/" "http://100.64.0.1/"]]
      (let [calls (atom [])
            ctx (tmp-ctx {} calls)
            e (err #(web-fetch/execute ctx {"url" u}))]
        (is (= :legos.web/blocked (:type e)) u)
        (is (empty? @calls) (str "no se conecto a " u))
        (fs/delete-tree (:web-cache-dir ctx)))))
  (testing "un nombre publico que resuelve a una red privada se bloquea"
    (let [calls (atom [])
          ctx (tmp-ctx {} calls :web-resolve (fake-resolve {"evil.example" (list (java.net.InetAddress/getByName "10.1.2.3"))}))]
      (is (= :legos.web/blocked (:type (err #(web-fetch/execute ctx {"url" "https://evil.example/"})))))
      (is (empty? @calls))
      (fs/delete-tree (:web-cache-dir ctx))))
  (testing "esquemas que no son http(s)"
    (let [ctx (tmp-ctx {} (atom []))]
      (is (= :legos.web/bad-url (:type (err #(web-fetch/execute ctx {"url" "file:///etc/passwd"})))))
      (is (= :legos.web/bad-url (:type (err #(web-fetch/execute ctx {"url" "ftp://example.com/x"})))))
      (fs/delete-tree (:web-cache-dir ctx)))))

(deftest redirects-are-guarded-hop-by-hop
  (let [calls (atom [])
        ctx (tmp-ctx {"https://example.com/go" {:status 302 :headers {"location" "http://127.0.0.1/admin"} :body (byte-array 0)}
                      "https://example.com/ok" {:status 301 :headers {"location" "/final"} :body (byte-array 0)}
                      "https://example.com/final" (html-resp page)}
                     calls)]
    (is (= :legos.web/blocked (:type (err #(web-fetch/execute ctx {"url" "https://example.com/go"})))))
    (is (= ["https://example.com/go"] @calls) "el salto a 127.0.0.1 nunca se pidio")
    (let [r (web-fetch/execute ctx {"url" "https://example.com/ok"})]
      (is (= "https://example.com/final" (get r "url")))
      (is (str/includes? (get r "content") "Example Domain")))
    (fs/delete-tree (:web-cache-dir ctx))))

(deftest caches-for-one-hour
  (let [calls (atom [])
        now (atom 1000000)
        ctx (tmp-ctx {"https://example.com/" (html-resp page)} calls :now-ms (fn [] @now))]
    (web-fetch/execute ctx {"url" "https://example.com/"})
    (web-fetch/execute ctx {"url" "https://example.com/"})
    (is (= 1 (count @calls)) "la segunda sale del cache")
    (web-fetch/execute ctx {"url" "https://example.com/" "format" "raw"})
    (is (= 2 (count @calls)) "otro formato, otra entrada")
    (reset! now (+ 1000000 (* 61 60 1000)))
    (web-fetch/execute ctx {"url" "https://example.com/"})
    (is (= 3 (count @calls)) "pasada la hora vuelve a bajarla")
    (fs/delete-tree (:web-cache-dir ctx))))

(deftest output-goes-through-the-budget
  (let [big (str "<html><body>" (apply str (repeat 3000 "<p>linea</p>")) "</body></html>")
        calls (atom [])
        ctx (tmp-ctx {"https://example.com/big" (html-resp big)} calls)
        r (web-fetch/execute ctx {"url" "https://example.com/big" "format" "text"})]
    (is (map? (get r "truncated")))
    (is (<= (count (str/split-lines (get r "content"))) 2000))
    (is (some? (get-in r ["truncated" :full-path])))
    (fs/delete-tree (:web-cache-dir ctx))
    (fs/delete-if-exists (get-in r ["truncated" :full-path]))))
