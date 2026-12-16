(ns kimun.http.routes
  "The routing table of the HTTP surface as data (`kimun.face.http.core`):
   one entry per route, each a thin handler over a CLI command
   (`views/command-route`) or over a projection/session view in
   `kimun.face.http.views`."
  (:require [clojure.string :as str]
            [kimun.ops.interface.models :as ops-models]
            [babashka.fs :as fs]
            [kimun.http.views :as v :refer [command-route run-command param]]
            [kimun.ops.interface.author :as author]
            [kimun.ops.interface.detector :as detector]
            [kimun.ops.interface.envelope :as env]
            [kimun.ops.interface.plugins :as plugins]))

(defn- fields
  "`GET /fields?doc=[&path=]`: calls `fields get DOC PATH` when `:path` is
   supplied; otherwise reads all fields of document `doc` via its projection."
  [request ctx]
  (let [doc (param request :doc)
        path (param request :path)]
    (cond
      (not (and (string? doc) (seq doc)))
      (v/missing-parameter :doc)

      (and (string? path) (seq path))
      (run-command ctx ["fields" "get" doc path])

      :else
      (let [rel (ops-models/normalize-path doc)]
        (v/with-session
         ctx
         (fn [db root]
           (let [abs (fs/path root rel)
                 proj (ops-models/linked-projection db root rel)]
             (cond
               (not (fs/regular-file? abs))
               (v/fail :docs/missing (str "document not found: " rel) {:path rel} 1)

               (nil? proj)
               (v/fail :docs/missing (str "no projection linked to document `" rel "`") {:path rel} 1)

               :else
               (let [raw (ops-models/raw-fields proj (slurp (str abs)))]
                 (env/ok "fields get"
                         {:data {:doc rel
                                 :projection (:name proj)
                                 :model (:name proj)
                                 :fields raw}}))))))))))

(defn- extract-route
  "`GET /extract?doc=[&model=]`: extracts payload of project document `doc`
   under `?model=` (or its linked projection)."
  [request ctx]
  (let [doc (param request :doc)
        model (param request :model)]
    (cond
      (not (and (string? doc) (seq doc)))
      (v/missing-parameter :doc)

      (and (string? model) (seq model))
      (run-command ctx ["extract" model "--input" doc])

      :else
      (let [rel (ops-models/normalize-path doc)]
        (v/with-session
         ctx
         (fn [db root]
           (let [abs (fs/path root rel)
                 proj (ops-models/linked-projection db root rel)]
             (cond
               (not (fs/regular-file? abs))
               (v/fail :docs/missing (str "document not found: " rel) {:path rel} 1)

               (nil? proj)
               (v/fail :docs/missing (str "no projection linked to document `" rel "`") {:path rel} 1)

               :else
               (let [d (ops-models/descriptor db proj)
                     payload (ops-models/extract d (slurp (str abs)))]
                 (env/ok "extract" {:data {:doc rel :model (:name proj) :payload payload}}))))))))))

(defn- render-route
  "`GET /render`: with `?model=` returns the projection template (or renders
   `?data=` payload path if given); with `?doc=` renders its extracted payload."
  [request ctx]
  (let [doc (param request :doc)
        model (param request :model)
        data-path (param request :data)]
    (cond
      (and (string? model) (seq model) (string? data-path) (seq data-path))
      (run-command ctx ["render" model "--data" data-path])

      (and (string? model) (seq model))
      (v/with-session
       ctx
       (fn [db _root]
         (let [proj (get-in db [:projections model])]
           (if-not proj
             (v/fail :cli/unknown-model (str "unknown projection model `" model "`") {:model model} 1)
             (let [d (ops-models/descriptor db proj)]
               (env/ok "render" {:data {:model model :template (:template d)}}))))))

      (and (string? doc) (seq doc))
      (let [rel (ops-models/normalize-path doc)]
        (v/with-session
         ctx
         (fn [db root]
           (let [abs (fs/path root rel)
                 proj (ops-models/linked-projection db root rel)]
             (cond
               (not (fs/regular-file? abs))
               (v/fail :docs/missing (str "document not found: " rel) {:path rel} 1)

               (nil? proj)
               (v/fail :docs/missing (str "no projection linked to document `" rel "`") {:path rel} 1)

               :else
               (let [d (ops-models/descriptor db proj)
                     payload (ops-models/extract d (slurp (str abs)))]
                 (env/ok "render" {:data {:doc rel :model (:name proj) :markdown (ops-models/render d payload)}})))))))

      :else
      (v/missing-parameter :doc))))

(defn- db-query
  "`POST /db/query` `{query}`: read-only S-expression/Datalog evaluation (`eval --read-only`)."
  [request ctx]
  (let [q (:query (:json request))]
    (if (and (string? q) (not (str/blank? q)))
      (run-command ctx ["eval" "--read-only" "--" q])
      (v/missing-parameter :query))))

(defn- eval-sexpr
  "`POST /api/eval` `{code, write?}`: evaluates S-expressions (`eval [--read-only] -- code`)."
  [request ctx]
  (let [{:keys [code query write]} (:json request)
        expr (or code query)]
    (if (and (string? expr) (not (str/blank? expr)))
      (run-command ctx (cond-> ["eval"]
                         (not (true? write)) (conj "--read-only")
                         true (into ["--" expr])))
      (v/missing-parameter :code))))

(defn- api-graph
  "`GET /api/graph` `[?relation=&kind=&limit=]`: Kernel DB graph `{:nodes :edges :stats}`."
  [request ctx]
  (let [rel (param request :relation)
        kind (param request :kind)
        lim-raw (param request :limit)
        lim (when (and (string? lim-raw) (re-matches #"\d+" lim-raw))
              (Long/parseLong lim-raw))
        opts (cond-> {}
               (and (string? rel) (seq rel)) (assoc :relation rel)
               (and (string? kind) (seq kind)) (assoc :kind kind)
               lim (assoc :limit lim))]
    (run-command ctx ["eval" "--read-only" "--" (str "(graph-data " (pr-str opts) ")")])))

(defn- grep-route
  "`GET /api/grep?pattern=[&glob=…]&[literal=1]&[ignore-case=1]&[context=N]&[limit=N]`: content search over the project files (`kimun grep PATTERN …`, the SDK `grep`). `glob` may repeat (the query parser keeps the last value of a key, so repeats are read from the raw query string); `pattern` is a regex unless `literal` is `1`/`true`."
  [request ctx]
  (let [pattern (or (param request :pattern) (param request :q))]
    (if-not (and (string? pattern) (not (str/blank? pattern)))
      (v/missing-parameter :pattern)
      (let [decode #(try (java.net.URLDecoder/decode % "UTF-8") (catch Exception _ %))
            globs (let [from-qs (if-let [qs (:query-string request)]
                                  (vec (keep (fn [pair]
                                                 (let [[k v] (str/split pair #"=" 2)]
                                                   (when (= "glob" (decode (or k ""))) (decode (or v "")))))
                                               (str/split qs #"&")))
                                  [])]
                    (if (seq from-qs) from-qs (some-> (param request :glob) vector)))
            flag (fn [k] (contains? #{"1" "true"} (param request k)))
            argv (cond-> ["grep"]
                   true (into (mapcat (fn [g] ["--glob" g]) globs))
                   (flag :literal) (conj "--literal")
                   (or (flag :ignore-case) (flag :ignore_case)) (conj "--ignore-case")
                   (param request :context) (into ["--context" (param request :context)])
                   (param request :limit) (into ["--limit" (param request :limit)])
                   true (into ["--" pattern]))]
        (run-command ctx argv)))))

(defn- search-route
  "`GET /api/search?q=QUERY[&k=N][&class=C]`: ranked lexical search over the graph's terms (`kimun search QUERY …`, the SDK `search-terms`, K6). Answers `{:query :hits [{:id :title :score :tags}] :options}`."
  [request ctx]
  (let [q (or (param request :q) (param request :query))]
    (if-not (and (string? q) (not (str/blank? q)))
      (v/missing-parameter :q)
      (run-command ctx (cond-> ["search" q]
                         (param request :k) (into ["--k" (param request :k)])
                         (param request :class) (into ["--class" (param request :class)]))))))

(defn- author-document
  "`GET /api/author/document?path=`: decomposed blocks, locators, AST outline, and types."
  [request ctx]
  (if-let [p (param request :path)]
    (if (str/blank? p)
      (v/missing-parameter :path)
      (run-command ctx ["eval" "--read-only" "--" (str "(decompose-doc " (pr-str p) ")")]))
    (v/missing-parameter :path)))

(defn- author-save
  "`POST /api/author/save` `{path, blocks|content}`: save edited blocks
   (`save-blocks!`) or full content (`write-file!`), one SDK call each; both
   answer `{:path :written :document}`."
  [request ctx]
  (let [{:keys [path blocks content]} (:json request)]
    (cond
      (or (not (string? path)) (str/blank? path)) (v/missing-parameter :path)
      (string? content)
      (run-command ctx ["eval" "--" (str "(write-file! " (pr-str path) " " (pr-str content) ")")])
      (sequential? blocks)
      (run-command ctx ["eval" "--" (str "(save-blocks! " (pr-str path) " " (pr-str (vec blocks)) ")")])
      :else
      (v/fail :serve/bad-body "Expected {path, blocks} or {path, content}" {} 6))))

(defn- author-edit
  "`POST /api/author/edit` `{path, edits, expected_hash|expected-hash, actor?, reason?, group?}`: apply exact
   replacements to an existing file (`edit-file!`); `expected_hash` is required and a
   mismatch writes nothing."
  [request ctx]
  (let [{:keys [path edits actor reason group]} (:json request)
        expected (or (get-in request [:json :expected_hash]) (get-in request [:json :expected-hash]))]
    (cond
      (or (not (string? path)) (str/blank? path)) (v/missing-parameter :path)
      (not (sequential? edits)) (v/missing-parameter :edits)
      (or (not (string? expected)) (str/blank? expected)) (v/missing-parameter :expected_hash)
      :else
      (let [opts (cond-> {:expected-hash expected}
                   (and (string? actor) (seq actor)) (assoc :actor actor)
                   (and (string? reason) (seq reason)) (assoc :reason reason)
                   (and (string? group) (seq group)) (assoc :group group))]
        (run-command ctx ["eval" "--" (str "(edit-file! " (pr-str path) " " (pr-str (vec edits)) " " (pr-str opts) ")")])))))

(defn- author-declare
  "`POST /api/author/declare` `{to, form, context?}`: validate and append one declaration form,
   signed by the author of this server: $KIMUN_AUTHOR of its environment, else
   `git config user.name` of its directory, else `kimun-http`."
  [request ctx]
  (let [{:keys [to form context]} (:json request)]
    (cond
      (or (not (string? to)) (str/blank? to)) (v/missing-parameter :to)
      (or (not (string? form)) (str/blank? form)) (v/missing-parameter :form)
      :else
      (let [opts (cond-> {:by (author/resolve-author nil (:env ctx) (:cwd ctx) "kimun-http")}
                   (and (string? context) (seq context)) (assoc :context context))]
        (run-command ctx ["eval" "--" (str "(declare-add! " (pr-str to) " " (pr-str form) " " (pr-str opts) ")")])))))

(defn- history-revert
  "`POST /api/history/revert` `{id|group, actor?, reason?}`: revert activities LIFO
   (`history revert`); a conflict writes nothing and answers its diffs."
  [request ctx]
  (let [{:keys [id group actor reason]} (:json request)
        argv (cond
               (and (string? id) (seq id) (not group)) ["history" "revert" id]
               (and (string? group) (seq group) (not id)) ["history" "revert" "--group" group]
               :else nil)]
    (if-not argv
      (v/fail :serve/bad-body "Expected {id} or {group} (exactly one)" {} 6)
      (run-command ctx (cond-> argv
                         (and (string? actor) (seq actor)) (into ["--actor" actor])
                         (and (string? reason) (seq reason)) (into ["--reason" reason]))))))

(defn- health
  "`GET /health`: delegates to `stores health`, always returning 200 with
   `{:status :verdict :moved :loose :missing}`."
  [_request ctx]
  (let [e (run-command ctx ["stores" "health"])
        d (:data e)]
    (if (:ok e)
      (env/ok "health" {:data d})
      (env/ok "health"
              {:data {:verdict "degraded"
                      :status "degraded"
                      :moved []
                      :loose []
                      :missing []
                      :findings [{:kind (get-in e [:error :type])
                                  :message (get-in e [:error :message])}]}}))))

(defn- ensure-detector!
  "Lazily opens and caches one resident `kimun.ops.detector` in `(:detector-box ctx)`."
  [ctx]
  (let [box (:detector-box ctx)]
    (if (instance? clojure.lang.IAtom box)
      (locking (:lock ctx)
        (or @box
            (let [det (detector/open-detector (v/project-root-of ctx) {:tolerant? true})]
              (reset! box det)
              det)))
      (detector/open-detector (v/project-root-of ctx) {:tolerant? true}))))

(defn- detector-status
  "`GET /detector/status`: snapshot of the server's resident mutation detector."
  [_request ctx]
  (let [det (ensure-detector! ctx)]
    (try
      (env/ok "detector status" {:data (detector/detector-status det)})
      (finally
        (when-not (:detector-box ctx)
          (detector/close-detector! det))))))

(defn- normalize-json-rule
  "Normalizes keyword fields (`:mutation`, `:action`, `:class`) in a JSON rule map."
  [r]
  (let [kw #(cond (keyword? %) %
                  (string? %) (keyword (str/replace % #"^:" ""))
                  :else %)]
    (cond-> r
      (contains? r :mutation) (update :mutation kw)
      (contains? r :action) (update :action kw)
      (and (contains? r :class) (contains? #{":*" "*"} (:class r))) (assoc :class :*))))

(defn- detector-tick
  "`POST /detector/tick`: advances the server's resident mutation detector by one
   cycle with optional `{:full? :dry-run? :execute? :rules}` JSON body."
  [request ctx]
  (let [body (or (:json request) {})
        det (ensure-detector! ctx)
        opts (cond-> {}
               (contains? body :full?) (assoc :full? (boolean (:full? body)))
               (contains? body :dry-run?) (assoc :dry-run? (boolean (:dry-run? body)))
               (contains? body :execute?) (assoc :execute? (boolean (:execute? body)))
               (contains? body :rules) (assoc :rules (mapv normalize-json-rule (:rules body))))]
    (try
      (env/ok "detector tick" {:data (detector/tick! det opts)})
      (finally
        (when-not (:detector-box ctx)
          (detector/close-detector! det))))))

(def routes
  "The routing table: a vector of `{:method :path :write? :paths :handler}`.
   `:paths` lists the parameters (body or query) that name a file of the
   project; `kimun.face.http.guard/check-inputs` confines them (and, on a
   `:write?` route, every document/model name) before the handler runs."
  [{:method :get :path "/health" :handler health}
   {:method :get :path "/stores/sense" :handler (command-route ["stores" "sense"])}
   {:method :get :path "/stores/health" :handler (command-route ["stores" "health"])}
   {:method :get :path "/doctor" :handler (command-route ["doctor"] :query {:only "--only"})}
   {:method :get :path "/detector/status" :handler detector-status}
   {:method :post :path "/detector/tick" :write? true :handler detector-tick}
   {:method :get :path "/schema" :handler v/schema}
   {:method :get :path "/graph" :handler v/graph}
   {:method :get :path "/lint" :handler v/lint}
   {:method :get :path "/ast" :handler v/ast}
   {:method :post :path "/save" :write? true :paths [:doc] :handler v/save}
   {:method :get :path "/fields" :paths [:doc] :handler fields}
   {:method :get :path "/extract" :paths [:doc] :handler extract-route}
   {:method :get :path "/render" :paths [:doc :data] :handler render-route}
   ;; kernel DB, plugins & universal types
   {:method :get :path "/plugins" :handler (command-route ["plugins" "list"])}
   {:method :get :path "/types/check" :handler (command-route ["types" "check"])}
   {:method :get :path "/db/summary" :handler (command-route ["eval" "(summary)"])}
   {:method :post :path "/db/query" :handler db-query}
   ;; unified S-expression, graph & authoring HTTP endpoints (`/api/*`)
   {:method :get :path "/api/catalog" :handler (command-route ["eval" "--read-only" "--" "(sdk-catalog)"])}
   {:method :post :path "/api/eval" :write? true :handler eval-sexpr}
   {:method :get :path "/api/graph" :handler api-graph}
   {:method :get :path "/api/grep" :handler grep-route}
   {:method :get :path "/api/search" :handler search-route}
   ;; the graph traversals of `kimun graph` (2026-12-13): the same argv, the same envelope
   {:method :get :path "/api/graph/node" :paths [:node]
    :handler (command-route ["graph" "node"] :positional [:node] :required [:node])}
   {:method :get :path "/api/graph/edges-from" :paths [:node]
    :handler (command-route ["graph" "edges-from"] :positional [:node] :required [:node])}
   {:method :get :path "/api/graph/edges-to" :paths [:node]
    :handler (command-route ["graph" "edges-to"] :positional [:node] :required [:node])}
   {:method :get :path "/api/graph/neighbors" :paths [:node]
    :handler (command-route ["graph" "neighbors"] :positional [:node] :required [:node]
                            :query {:relation "--relation"})}
   {:method :get :path "/api/graph/descendants" :paths [:node]
    :handler (command-route ["graph" "descendants"] :positional [:node] :required [:node :relation]
                            :query {:relation "--relation"})}
   {:method :get :path "/api/graph/cycles"
    :handler (command-route ["graph" "cycles"] :query {:relation "--relation" :limit "--limit"})}
   {:method :get :path "/api/graph/parent" :paths [:node]
    :handler (command-route ["graph" "parent"] :positional [:node] :required [:node :relation]
                            :query {:relation "--relation"})}
   {:method :get :path "/api/graph/roots"
    :handler (command-route ["graph" "roots"] :required [:relation] :query {:relation "--relation"})}
   {:method :get :path "/api/graph/export"
    :handler (command-route ["graph" "export"] :query {:relation "--relation"})}
   {:method :get :path "/api/graph/find"
    :handler (command-route ["graph" "find"] :positional [:q] :required [:q]
                            :query {:kind "--kind" :limit "--limit"})}
   {:method :get :path "/api/graph/path"
    :handler (command-route ["graph" "path"] :positional [:from :to] :required [:from :to]
                            :query {:relation "--relation"}
                            :argv-fn (fn [request] (when (#{"1" "true"} (param request :directed))
                                                     ["--directed"])))}
   {:method :get :path "/api/graph/order"
    :handler (command-route ["graph" "order"] :query {:relation "--relation"})}
   {:method :get :path "/api/graph/components"
    :handler (command-route ["graph" "components"] :query {:relation "--relation"})}
   {:method :get :path "/api/graph/similar" :paths [:node]
    :handler (command-route ["graph" "similar"] :positional [:node] :required [:node]
                            :query {:relation "--relation" :limit "--limit"})}
   {:method :get :path "/api/types" :handler (command-route ["eval" "--read-only" "--" "(type-report)"])}
   {:method :get :path "/api/plugins" :handler (command-route ["plugins" "list"])}
   {:method :get :path "/api/models" :handler (command-route ["models" "list"])}
   {:method :get :path "/api/models/check"
    :handler (command-route ["models" "check"]
                            :argv-fn (fn [request] (when-let [n (param request :name)] [n])))}
   {:method :get :path "/api/models/show" :paths [:name]
    :handler (command-route ["models" "show"] :positional [:name] :required [:name])}
   {:method :get :path "/api/author/document" :paths [:path] :handler author-document}
   {:method :post :path "/api/author/save" :write? true :paths [:path] :handler author-save}
   {:method :post :path "/api/author/declare" :write? true :paths [:to] :handler author-declare}
   {:method :post :path "/api/author/edit" :write? true :paths [:path] :handler author-edit}
   {:method :get :path "/api/history" :handler (command-route ["history" "list"]
                                                              :query {:group "--group" :actor "--actor" :path "--path" :since "--since"})}
   {:method :get :path "/api/history/show" :paths [:id]
    :handler (command-route ["history" "show"] :positional [:id] :required [:id])}
   {:method :post :path "/api/history/revert" :write? true :handler history-revert}])
