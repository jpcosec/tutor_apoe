(ns legos.web-fetch.core
  "El lego `web.fetch` {url, format?=markdown, timeout?=30}: baja una pagina http(s)
   publica y la entrega como markdown (pandoc), texto o crudo, pasando por el
   presupuesto de salida. No cambia el mundo (efecto `none`).

   Guarda SSRF: antes de conectar (y en cada redireccion, que se sigue a mano)
   el host se resuelve y se rechaza si es loopback, red privada, link-local,
   CGNAT, multicast o `.local`/`localhost` (`:legos.web/blocked`). Limite
   conocido: la conexion vuelve a resolver el nombre, asi que un DNS que
   cambie entre la guarda y la conexion no se cubre.

   El transporte HTTP y el resolvedor DNS son inyectables en el ctx
   (`:web-http`, `:web-resolve`) para que los tests no usen la red."
  (:require [babashka.fs :as fs]
            [babashka.http-client :as http]
            [babashka.process :as process]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [legos.kit.interface :as kit])
  (:import (java.net InetAddress URI)))

(def ^:private max-bytes (* 5 1024 1024))
(def ^:private max-redirects 5)
(def ^:private cache-ttl-ms (* 60 60 1000))
(def ^:private user-agent
  "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36")

;; --- guarda SSRF -------------------------------------------------------------

(defn blocked-address?
  "True when `addr` (an InetAddress) is loopback, any-local, private, link-local,
   multicast, CGNAT, reserved or IPv6 unique-local."
  [^InetAddress addr]
  (let [b (.getAddress addr)
        u (fn [i] (bit-and 0xff (aget b i)))]
    (boolean
     (or (.isLoopbackAddress addr) (.isAnyLocalAddress addr) (.isSiteLocalAddress addr)
         (.isLinkLocalAddress addr) (.isMulticastAddress addr)
         (case (alength b)
           4 (or (zero? (u 0)) (and (= 100 (u 0)) (<= 64 (u 1) 127)) (>= (u 0) 240))
           16 (= 0xfc (bit-and (u 0) 0xfe))
           false)))))

(defn- blocked-name? [host]
  (let [h (str/lower-case host)]
    (or (= "localhost" h) (str/ends-with? h ".localhost") (str/ends-with? h ".local"))))

(defn- default-resolve [host] (seq (InetAddress/getAllByName host)))

(defn guard-url!
  "Raises `:legos.web/bad-url` unless `url` is absolute http(s), and
   `:legos.web/blocked` when its host (or any address it resolves to) is not public.
   Returns the parsed URI."
  [resolve url]
  (let [uri (try (URI. url) (catch Exception _ nil))
        host (some-> uri .getHost)]
    (when-not (and uri host (#{"http" "https"} (some-> (.getScheme uri) str/lower-case)))
      (kit/fail! :legos.web/bad-url (str "web.fetch needs an absolute http(s) url, got: " url) {:url url}))
    (when (blocked-name? host)
      (kit/fail! :legos.web/blocked (str "blocked host: " host) {:url url :host host}))
    (let [addrs (try (resolve (str/replace host #"^\[|\]$" ""))
                     (catch Exception e
                       (kit/fail! :legos.web/fetch-failed (str "cannot resolve " host ": " (ex-message e)) {:url url})))]
      (when (empty? addrs)
        (kit/fail! :legos.web/fetch-failed (str "cannot resolve " host) {:url url}))
      (when-let [bad (first (filter blocked-address? addrs))]
        (kit/fail! :legos.web/blocked
                   (str "blocked address " (.getHostAddress ^InetAddress bad) " for host " host
                        " (loopback, private, link-local and reserved networks are not fetched)")
                   {:url url :host host :address (.getHostAddress ^InetAddress bad)})))
    uri))

;; --- transporte --------------------------------------------------------------

(defn- read-capped [^java.io.InputStream in limit]
  (with-open [in in]
    (let [out (java.io.ByteArrayOutputStream.)
          buf (byte-array 8192)]
      (loop [n 0]
        (let [r (.read in buf 0 (int (min (alength buf) (- (inc limit) n))))]
          (cond (neg? r) {:bytes (.toByteArray out) :capped? false}
                (> (+ n r) limit) (do (.write out buf 0 (int (- limit n)))
                                      {:bytes (.toByteArray out) :capped? true})
                :else (do (.write out buf 0 r) (recur (+ n r)))))))))

(defn default-http
  "One HTTP GET hop without following redirects. `{:url :timeout-ms :max-bytes}`
   -> `{:status :headers {lowercase-name value} :body bytes :capped? bool}`."
  [{:keys [url timeout-ms max-bytes]}]
  (let [client (http/client {:follow-redirects :never :connect-timeout timeout-ms})
        r (http/get url {:client client :timeout timeout-ms :throw false :as :stream
                         :headers {"User-Agent" user-agent
                                   "Accept" "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.5"
                                   "Accept-Language" "en-US,en;q=0.8"}})
        {:keys [bytes capped?]} (read-capped (:body r) max-bytes)]
    {:status (:status r)
     :headers (into {} (map (fn [[k v]] [(str/lower-case (name k)) (if (sequential? v) (first v) v)])) (:headers r))
     :body bytes :capped? capped?}))

(defn- fetch-following
  "GET `url` following up to 5 redirects by hand, guarding every hop."
  [{:keys [http resolve timeout-ms]} url]
  (loop [url url hops 0]
    (guard-url! resolve url)
    (let [r (http {:url url :timeout-ms timeout-ms :max-bytes max-bytes})
          loc (get-in r [:headers "location"])]
      (cond
        (and (#{301 302 303 307 308} (:status r)) loc)
        (if (>= hops max-redirects)
          (kit/fail! :legos.web/fetch-failed "too many redirects" {:url url})
          (recur (str (.resolve (URI. url) ^String loc)) (inc hops)))
        :else (assoc r :url url)))))

;; --- contenido ---------------------------------------------------------------

(defn- charset-of [content-type]
  (or (some-> (re-find #"(?i)charset=([\w-]+)" (str content-type)) second)
      "UTF-8"))

(defn- decode [^bytes bs content-type]
  (try (String. bs ^String (charset-of content-type))
       (catch Exception _ (String. bs "UTF-8"))))

(defn- strip-noise [html]
  (-> html
      (str/replace #"(?is)<script\b.*?</script\s*>" "")
      (str/replace #"(?is)<style\b.*?</style\s*>" "")
      (str/replace #"(?is)<noscript\b.*?</noscript\s*>" "")))

(defn html->text
  "Converts `html` with pandoc: `markdown` (gfm without raw html) or `text` (plain)."
  [html fmt]
  (let [to (if (= "text" fmt) "plain" "gfm-raw_html")
        r (try (process/shell {:in (strip-noise html) :out :string :err :string :continue true}
                              "pandoc" "-f" "html" "-t" to "--wrap=none")
               (catch Exception e
                 (kit/fail! :legos.web/no-pandoc (str "pandoc is not available: " (ex-message e)) {})))]
    (when-not (zero? (:exit r))
      (kit/fail! :legos.web/convert-failed (str "pandoc failed: " (str/trim (:err r))) {}))
    (str/trim (:out r))))

;; --- cache -------------------------------------------------------------------

(defn- cache-file [ctx url fmt]
  (fs/path (or (:web-cache-dir ctx) "runs/agent-dev/web-cache")
           (str (kit/sha256 (.getBytes (str url "\n" fmt) "UTF-8")) ".edn")))

(defn- now-ms [ctx] ((or (:now-ms ctx) #(System/currentTimeMillis))))

(defn- cache-read [ctx url fmt]
  (let [f (cache-file ctx url fmt)]
    (when (fs/regular-file? f)
      (let [{:keys [stored-at value]} (try (edn/read-string (slurp (str f))) (catch Exception _ nil))]
        (when (and stored-at (< (- (now-ms ctx) stored-at) cache-ttl-ms)) value)))))

(defn- cache-write! [ctx url fmt value]
  (let [f (cache-file ctx url fmt)]
    (fs/create-dirs (fs/parent f))
    (spit (str f) (pr-str {:stored-at (now-ms ctx) :value value}))))

;; --- execute -----------------------------------------------------------------

(defn execute
  "Fetches `url` and returns `{url status content-type content truncated}`."
  [ctx inputs]
  (let [url (str/trim (str (kit/getk inputs "url")))
        fmt (or (some-> (kit/getk inputs "format") str str/lower-case not-empty) "markdown")
        _ (when-not (#{"markdown" "text" "raw"} fmt)
            (kit/fail! :legos.web/bad-format (str "format must be markdown, text or raw, got: " fmt) {:format fmt}))
        timeout (-> (kit/num-input inputs "timeout" 30) (max 1) (min 120))
        resolve (or (:web-resolve ctx) default-resolve)
        _ (guard-url! resolve url)
        shown (fn [{:keys [content] :as v}]
                (let [o (kit/overflow ctx content {})]
                  {"url" (:url v) "status" (:status v) "content-type" (:content-type v)
                   "content" (:text o)
                   "truncated" (let [t (:truncated o)]
                                 (cond-> t (:body-capped v) ((fnil assoc {}) :body-limit-bytes max-bytes)))}))
        hit (cache-read ctx url fmt)]
    (if hit
      (shown hit)
      (let [r (fetch-following {:http (or (:web-http ctx) default-http) :resolve resolve :timeout-ms (* 1000 timeout)} url)
            ct (str (get-in r [:headers "content-type"]))
            body (decode (:body r) ct)
            content (if (and (not= "raw" fmt) (re-find #"(?i)html" ct)) (html->text body fmt) body)
            v {:url (:url r) :status (:status r) :content-type ct :content content :body-capped (:capped? r)}]
        (when (<= 200 (:status r) 299) (cache-write! ctx url fmt v))
        (shown v)))))
