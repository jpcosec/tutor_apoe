(ns kimun.session.session
  "Stateful Ring 2 live Kernel REPL session powered by `sci.core` and
   `kimun.kernel.graph.db`. Evaluates S-expressions inside a namespace-pinned,
   sandboxed `sci` context with full Clojure (`defn`, `def`, `let`, `for`,
   `map`, `filter`) plus live DB/REPL forms (`def-relation`, `relation`,
   `assert-prop`, `def-type`, `type-of`, `def-plugin`, `def-command`,
   `def-hook`, `at`,
   `files`, `q`, `about`, `about-path`, `terms`, `typed`, `types`, `plugins`,
   `commands`, `relations`, `summary`, `help`), loads governed sources, and
   dispatches dynamic plugin commands."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [kimun.base.interface.canon :as canon]
            [kimun.ports.interface.default :as host-default]
            [kimun.query.interface.datalog :as datalog]
            [kimun.action.interface.hooks :as hooks]
            [kimun.graph.interface.db :as db]
            [kimun.graph.interface.hierarchy :as hierarchy]
            [kimun.graph.interface.literal :as literal]
            [kimun.base.interface.err :as err]
            [kimun.declare.interface.gate :as gate]
            [kimun.declare.interface.resolve :as resolve]
            [kimun.models.interface.projection :as projection]
            [kimun.scxml.interface :as scxml]
            [kimun.session.engine :as engine]
            [kimun.session.repl :as repl]
            [kimun.graph.interface.types :as types]
            [sci.core :as sci])
  (:import [java.io BufferedInputStream BufferedOutputStream PushbackReader]
           [java.util.zip GZIPInputStream GZIPOutputStream]))

(def ^:dynamic *shape-violations-fn*
  "Dynamic callback bound by the SDK hook executor to evaluate
   `(shape-violations ctx shape-name)` against the pending write."
  nil)

(defn with-shape-violations-fn
  "Calls `thunk` with `*shape-violations-fn*` bound to `shape-fn`: the only way
   for a caller outside this component to bind the dynamic var (through the
   interface, never by requiring the impl namespace)."
  [shape-fn thunk]
  (binding [*shape-violations-fn* shape-fn]
    (thunk)))

(defn- regex-escape
  "Escapes regex metacharacter `c`."
  [c]
  (if (contains? #{\\ \. \[ \] \{ \} \( \) \* \+ \? \^ \$ \|} c)
    (str "\\" c)
    (str c)))

(defn- clean-path
  "Normalizes path `p` by replacing backslashes and stripping leading `./`."
  [p]
  (-> (str p)
      (str/replace "\\" "/")
      (str/replace #"^(\./)+" "")))

(defn- match-glob?
  "Matches normalized file path `path` against glob `pattern` (`*`, `**`, `?`)."
  [pattern path]
  (let [pat (clean-path pattern)
        p (clean-path path)
        cs (vec pat)
        n (count cs)
        rx (loop [i 0 out []]
             (if (>= i n)
               (re-pattern (str "\\A" (apply str out) "\\z"))
               (let [c (nth cs i)]
                 (cond
                   (and (= c \*) (< (inc i) n) (= \* (nth cs (inc i))))
                   (if (and (< (+ i 2) n) (= \/ (nth cs (+ i 2))))
                     (recur (+ i 3) (conj out "(?:.*/)?"))
                     (recur (+ i 2) (conj out ".*")))

                   (= c \*)
                   (recur (inc i) (conj out "[^/]*"))

                   (= c \?)
                   (recur (inc i) (conj out "[^/]"))

                   :else
                   (recur (inc i) (conj out (regex-escape c)))))))]
    (boolean (re-matches rx p))))

(defn- name-str
  "Converts string, symbol, or keyword `x` into a non-blank string."
  [x label]
  (let [s (cond
            (string? x)  x
            (symbol? x)  (str x)
            (keyword? x) (if-let [ns-part (namespace x)]
                           (str ns-part "/" (name x))
                           (name x))
            :else        nil)]
    (when-not (and (string? s) (not (str/blank? s)))
      (err/raise :session/invalid-arg
                 (str label " must be a non-blank name, got " (pr-str x))
                 {:label label :value x}))
    s))

(defn- node-of
  "Converts evaluated argument `v` into a canonical DB node, raising
   `:session/bad-node` if invalid."
  [v]
  (let [v' (if (map? v) (with-meta v nil) v)]
    (cond
      (symbol? v') (let [s (str v')]
                     (if (and (nil? (namespace v')) (str/starts-with? s "prop:") (< 5 (count s)))
                       {:proposition (subs s 5)}
                       {:term s}))
      (and (map? v') (string? (:id v')) (contains? v' :r) (contains? v' :a) (contains? v' :b))
      {:proposition (:id v')}
      (vector? v') (mapv node-of v')
      (not= :unknown (types/node-kind v')) v'
      :else
      (err/raise :session/bad-node
                 (str "argument must be a term, tagged node, vector of nodes, proposition, or scalar literal; got " (pr-str v))
                 {:value v}))))

(defn- session-resolve-opts
  "Builds option map passed to `kimun.lib.declare.resolve/{arg-form,name-arg-form,expand-shape-val}`."
  [target-ns referred-helpers reserved-syms active-scope active-aliases active-canon active-shape-aliases db resolve-scope?]
  (let [ctx-str (str target-ns)
        scope (or @active-scope
                  (let [rels (:relations db)
                        local-dyn (into #{}
                                        (for [[k _] rels
                                              :let [i (.indexOf ^String k "/")]
                                              :when (and (not (neg? i))
                                                         (= (subs k 0 i) ctx-str))]
                                          (subs k (inc i))))
                        local-types (into #{} (map str) (keys (:types db)))]
                    (resolve/build-scope {:context target-ns
                                          :local local-dyn
                                          :local-types local-types
                                          :aliases @active-aliases
                                          :active-canon @active-canon})))]
    {:context-sym target-ns
     :referred-helpers referred-helpers
     :reserved-syms reserved-syms
     :aliases (or @active-shape-aliases @active-aliases)
     :scope scope
     :resolve-scope? resolve-scope?}))

(defn- split-cmd
  "Splits `plugin/cmd` string, defaulting plugin to `default-plugin` when unqualified."
  [default-plugin s]
  (if-let [idx (str/index-of s "/")]
    [(subs s 0 idx) (subs s (inc idx))]
    [(str default-plugin) s]))

(defn- sync-engine!
  "Synchronizes kernel `db` into attached `EngineStore` `eng` (without clearing
   unrelated state unless `opts` asks for `:full-sync?` / `:retract-sources`)."
  [eng db opts]
  (when eng
    (engine/apply-delta! eng (assoc opts :db-after db))))

(defn- delta-sync-opts
  "Builds incremental `:delta-db` and `:seq-offset` options for `sync-engine!`
   when `ops` only appends new `:assert` or `:def-relation` entries and
   `prev-db` has no `:type-bindings`."
  [prev-db db ops]
  (let [before-n (count (:propositions prev-db))
        after-n (count (:propositions db))
        assert-n (count (filter #(= :assert (:op %)) ops))]
    (if (and (seq ops)
             (every? #(#{:assert :def-relation} (:op %)) ops)
             (= (- after-n before-n) assert-n)
             (empty? (:type-bindings prev-db)))
      (let [new-props (subvec (:propositions db) before-n)
            prev-rels (set (keys (:relations prev-db)))
            new-rels (into {} (remove (comp prev-rels key)) (:relations db))
            delta-db (assoc (db/empty-db)
                            :propositions new-props
                            :relations new-rels)]
        {:delta-db delta-db :seq-offset before-n})
      {})))

(defn- transact-one!
  "Applies `op` to `:db` inside `state` atom under `host`, syncing attached
   `EngineStore` when present."
  [state host op]
  (let [prev-box (volatile! nil)
        {:keys [db engine]} (swap! state (fn [s]
                                          (vreset! prev-box (:db s))
                                          (update s :db #(db/transact % host [op]))))]
    (sync-engine! engine db (delta-sync-opts @prev-box db [op]))
    db))

(defn- last-prop-of
  "Fetches the proposition just asserted or deduplicated in `db`."
  [db prev-count r a b ctx]
  (if (> (count (:propositions db)) prev-count)
    (peek (:propositions db))
    (first (filter #(and (= (:r %) r)
                         (= (:a %) a)
                         (= (:b %) b)
                         (= (:context %) ctx))
                   (:propositions db)))))

(defn- form-note
  "The provenance note in the metadata of `form`: the present keys among
   `:by :reason :replaces :probability` (`^{:by \"jp\" :reason \"why\"} (r a b)`),
   so a declared proposition keeps its :reason/:replaces in the session as
   written (K5). `:by`/`:reason`/`:replaces` must be strings when present;
   anything else raises `:session/invalid-arg`."
  [form]
  (let [m (select-keys (meta form) [:by :reason :replaces :probability])]
    (doseq [k [:by :reason :replaces]]
      (when-not (or (nil? (get m k)) (string? (get m k)))
        (err/raise :session/invalid-arg (str "the " k " of a declaration must be a string, got " (pr-str (get m k)))
                   {k (pr-str (get m k)) :line (:line (meta form))})))
    m))

(defn- form-by
  "The author `:by` in the metadata of `form` (`^{:by \"jp\"} (r a b)`): a string or
   nil; anything else raises `:session/invalid-arg`."
  [form]
  (let [by (:by (meta form))]
    (when-not (or (nil? by) (string? by))
      (err/raise :session/invalid-arg (str "the :by of a declaration must be a string, got " (pr-str by))
                 {:by (pr-str by) :line (:line (meta form))}))
    by))

(defn- quote-hook-when
  "The spec form of a `def-hook` with its `:when` quoted when it is a literal
   Datalog vector or map, so `?vars` are not evaluated; any other form as is."
  [spec-form]
  (if (and (map? spec-form)
           (or (vector? (:when spec-form)) (map? (:when spec-form))))
    (assoc spec-form :when (list 'quote (:when spec-form)))
    spec-form))

(defn- session-impl-fns
  "Builds the `kimun.session.impl` runtime functions bound to `state`, `host`,
   and dynamic `*ctx*`, `*at*`, `*aliases*`, `*ns-meta*`, `*canon*`, and `*scope*` atoms.
   `state` may be an atom or a zero-arg thunk returning the active state atom."
  ([state host active-ctx active-at qualify-rel? extra-syms allow-writes?]
   (session-impl-fns state host active-ctx active-at (atom {}) (atom {}) (atom #{}) (atom nil) (atom nil) qualify-rel? extra-syms allow-writes?))
  ([state host active-ctx active-at active-aliases active-ns-meta active-canon active-scope active-shape-aliases qualify-rel? extra-syms allow-writes?]
   (let [get-state (if (fn? state) state (constantly state))
         reserved-syms (into gate/vocabulary-symbols extra-syms)
         ensure-writable! (fn []
                            (when-not allow-writes?
                              (err/raise :eval/read-only
                                         "expression attempted to mutate the DB in --read-only mode"
                                         {})))
         ctx-now (fn [] @active-ctx)
         ns-how (fn [] (or (:how @active-ns-meta) :declared))
         ns-by (fn [by] (or by (:by @active-ns-meta)))
         at-now (fn [line]
                  (let [base @active-at]
                    (cond
                      (and base (pos-int? line)) (assoc base :line line)
                      base base
                      :else nil)))
         assert-fn
         (fn [line r a b & [by]]
           (ensure-writable!)
           (let [cur-st (get-state)
                 r-raw (name-str r "relation")
                 ctx-str (ctx-now)
                 r-str (if (and qualify-rel? ctx-str (not (str/includes? r-raw "/")))
                         (let [q (str ctx-str "/" r-raw)]
                           (if (contains? (db/relations (:db @cur-st)) q) q r-raw))
                         r-raw)
                 a' (node-of a)
                 b' (node-of b)
                 prev-n (count (:propositions (:db @cur-st)))
                 note (when (map? by) by)
                 db' (transact-one! cur-st host
                                    (cond-> {:op :assert :r r-str :a a' :b b'
                                             :context ctx-str :at (at-now line) :how (ns-how) :by (ns-by (if note (:by note) by))}
                                      (:reason note) (assoc :reason (:reason note))
                                      (:replaces note) (assoc :replaces (:replaces note))
                                      (some? (:probability note)) (assoc :probability (:probability note))))
                 p (last-prop-of db' prev-n r-str a' b' ctx-str)]
             (with-meta p {::proposition true})))
         def-rel-fn
         (fn [line r doc & [opts by]]
           (ensure-writable!)
           (let [r-str (name-str r "relation")
                 ctx-str (ctx-now)
                 rel-ctx (when qualify-rel? ctx-str)
                 qname (if (and rel-ctx (not (str/includes? r-str "/")))
                         (str rel-ctx "/" r-str)
                         r-str)
                 _ (when (and (some? opts) (not (map? opts)))
                     (err/raise :session/invalid-arg
                                (str "the options of relation `" r-str "` must be a map, got " (pr-str opts))
                                {:relation r-str :line line}))
                 kind (or (:kind opts) :property)
                 db' (transact-one! (get-state) host
                                    {:op :def-relation :relation r-str :doc doc :kind kind
                                     :context rel-ctx :at (at-now line) :how (ns-how) :by (ns-by by)})]
             (when (and qualify-rel? @active-scope)
               (swap! active-scope update :local (fnil conj #{}) r-str))
             (get-in db' [:relations qname])))
         def-type-fn
         (fn [line nm spec & [by]]
           (ensure-writable!)
           (let [k (name-str nm "type name")
                 db' (transact-one! (get-state) host
                                    {:op :def-type :name k :spec spec
                                     :context (ctx-now) :at (at-now line) :how (ns-how) :by (ns-by by)})]
             (when @active-scope
               (swap! active-scope update :local-types (fnil conj #{}) k))
             (get-in db' [:types k])))
         type-of-fn
         (fn [line target type-nm & [by]]
           (ensure-writable!)
           (let [cur-st (get-state)
                 t-node (node-of target)
                 type-str (name-str type-nm "type name")
                 ctx-str (ctx-now)
                 prev-n (count (:propositions (:db @cur-st)))
                 db' (transact-one! cur-st host
                                    {:op :bind-type :target t-node :type type-str
                                     :context ctx-str :at (at-now line) :how (ns-how) :by (ns-by by)})
                 p (last-prop-of db' prev-n "isa" t-node {:term type-str} ctx-str)]
             (with-meta p {::proposition true})))
         def-view-fn
         (fn [line nm doc spec & [by]]
           (ensure-writable!)
           (let [k (name-str nm "view name")
                 db' (transact-one! (get-state) host
                                    {:op :def-view :name k :doc doc :spec spec
                                     :context (ctx-now) :at (at-now line) :how (ns-how) :by (ns-by by)})]
             (get-in db' [:views k])))
         def-proj-fn
         (fn [line nm doc spec & [by]]
           (ensure-writable!)
           (let [k (name-str nm "projection name")
                 db' (transact-one! (get-state) host
                                    {:op :def-projection :name k :doc doc :spec spec
                                     :context (ctx-now) :at (at-now line) :how (ns-how) :by (ns-by by)})]
             (get-in db' [:projections k])))
         def-plugin-fn
         (fn [line nm spec & [by]]
           (ensure-writable!)
           (let [k (name-str nm "plugin name")
                 db' (transact-one! (get-state) host
                                    {:op :def-plugin :name k :spec spec
                                     :context (ctx-now) :at (at-now line) :how (ns-how) :by (ns-by by)})]
             (get-in db' [:plugins k])))
         def-hook-fn
         (fn [line nm doc spec & [by]]
           (ensure-writable!)
           (let [cur-st (get-state)
                 k (name-str nm "hook name")
                 db' (transact-one! cur-st host
                                    {:op :def-hook :name k :doc doc :spec spec
                                     :context (ctx-now) :at (at-now line) :how (ns-how) :by (ns-by by)})]
             (swap! cur-st assoc-in [:hook-fns k] (:run spec))
             (get-in db' [:hooks k])))
         def-cmd-fn
         (fn [line args & [by]]
           (ensure-writable!)
           (let [cur-st (get-state)
                 ctx-str (or (ctx-now) "default")
                 [p-str c-str spec handler]
                 (case (count args)
                   2 (let [[t sp] args
                           t-str (name-str t "command name")
                           [p c] (split-cmd ctx-str t-str)]
                       [p c sp (:handler sp)])
                   3 (let [[a b c] args]
                       (if (map? b)
                         (let [t-str (name-str a "command name")
                               [p cmd] (split-cmd ctx-str t-str)]
                           [p cmd b (or c (:handler b))])
                         [(name-str a "plugin name")
                          (name-str b "command name")
                          c
                          (:handler c)]))
                   4 (let [[p c sp h] args]
                       [(name-str p "plugin name")
                        (name-str c "command name")
                        sp
                        (or h (:handler sp))])
                   (err/raise :session/arity
                              (str "`def-command` takes 2 to 4 arguments, got " (count args))
                              {:arity (count args)}))]
             (when (and (some? handler) (not (fn? handler)))
               (err/raise :session/invalid-arg
                          (str "`def-command` handler must be a function, got " (pr-str handler))
                          {:plugin p-str :name c-str}))
             (let [db' (transact-one! cur-st host
                                      {:op :def-command :plugin p-str :name c-str
                                       :spec spec :context (ctx-now) :at (at-now line) :how (ns-how) :by (ns-by by)})
                   cmd-key (str p-str "/" c-str)]
               (when handler
                 (swap! cur-st assoc-in [:handlers cmd-key] handler))
               (get-in db' [:commands cmd-key]))))
         expand-rel
         (fn [ns-sym referred-helpers r form env args resolver]
           (let [line (or (:line (meta form)) 0)
                 opts (session-resolve-opts ns-sym referred-helpers reserved-syms active-scope active-aliases active-canon active-shape-aliases (:db @(get-state)) false)]
             (when-not (= 2 (count args))
               (err/raise :session/arity
                          (str "relation `" r "` takes 2 arguments, got " (count args))
                          {:relation (str r) :arity (count args) :line line}))
             (let [[a b] (map #(resolve/arg-form opts env resolver %) args)]
               (list 'kimun.session.impl/assert line (list 'quote r) a b (form-note form)))))
         expand-rel-as
         (fn [r form env args resolver]
           (let [ns-sym (symbol (or (ctx-now) "kimun.session"))]
             (expand-rel ns-sym #{} r form env args resolver)))
         expand-def-rel
         (fn [ns-sym referred-helpers form env args resolver]
           (let [line (or (:line (meta form)) 0)
                 opts-r (session-resolve-opts ns-sym referred-helpers reserved-syms active-scope active-aliases active-canon active-shape-aliases (:db @(get-state)) false)]
             (when-not (<= 2 (count args) 3)
               (err/raise :session/arity
                          (str "`def-relation` takes 2 or 3 arguments (name, docstring, optional {:kind ...}), got " (count args))
                          {:arity (count args) :line line}))
             (let [[r doc opts] args]
               (if (and (symbol? r) (nil? (namespace r)) (not (contains? env r)))
                 (let [qname (if qualify-rel? (symbol (str ns-sym) (str r)) r)
                       def-call (list 'kimun.session.impl/def-relation line (list 'quote r) doc opts (form-by form))]
                   (if (contains? gate/no-local-macro-syms r)
                     def-call
                     (list 'do
                           (list 'let ['res def-call]
                                 (list 'defmacro r '[& args]
                                       (list 'kimun.session.impl/expand-rel (list 'quote ns-sym) (list 'quote referred-helpers) (list 'quote qname) '&form '&env 'args 'resolve))
                                 'res))))
                 (list 'kimun.session.impl/def-relation
                       line
                       (resolve/arg-form opts-r env resolver r)
                       doc
                       opts
                       (form-by form))))))
         expand-assert
         (fn [ns-sym referred-helpers form env args resolver]
           (let [line (or (:line (meta form)) 0)
                 opts (session-resolve-opts ns-sym referred-helpers reserved-syms active-scope active-aliases active-canon active-shape-aliases (:db @(get-state)) false)]
             (when-not (= 3 (count args))
               (err/raise :session/arity
                          (str "`assert-prop` takes 3 arguments (r a b), got " (count args))
                          {:arity (count args) :line line}))
             (let [[r a b] args
                   r' (cond
                        (and (symbol? r)
                             (not (contains? env r))
                             (or (some? (namespace r))
                                 (let [v (resolver r)] (or (nil? v) (:macro (meta v))))))
                        (list 'quote (symbol (or (resolve/resolve-name (:scope opts) r) (str r))))

                        :else r)]
               (list 'kimun.session.impl/assert
                     line
                     r'
                     (resolve/arg-form opts env resolver a)
                     (resolve/arg-form opts env resolver b)
                     (form-note form)))))
         expand-def-type
         (fn [ns-sym referred-helpers form env args resolver]
           (let [line (or (:line (meta form)) 0)
                 opts (session-resolve-opts ns-sym referred-helpers reserved-syms active-scope active-aliases active-canon active-shape-aliases (:db @(get-state)) false)]
             (when-not (= 2 (count args))
               (err/raise :session/arity "`def-type` takes 2 arguments (name spec)" {:arity (count args) :line line}))
             (list 'kimun.session.impl/def-type
                   line
                   (resolve/name-arg-form opts env resolver (first args))
                   (second args)
                   (form-by form))))
         expand-type-of
         (fn [ns-sym referred-helpers form env args resolver]
           (let [line (or (:line (meta form)) 0)
                 opts (session-resolve-opts ns-sym referred-helpers reserved-syms active-scope active-aliases active-canon active-shape-aliases (:db @(get-state)) true)]
             (when-not (= 2 (count args))
               (err/raise :session/arity "`type-of` takes 2 arguments (target type-name)" {:arity (count args) :line line}))
             (list 'kimun.session.impl/type-of
                   line
                   (resolve/arg-form opts env resolver (first args))
                   (resolve/name-arg-form opts env resolver (second args))
                   (form-by form))))
         store-ns-fn
         (fn [op line prefix opts & [by]]
           (ensure-writable!)
           (let [[p iri] (gate/check-store-ns-args line prefix opts)]
             (transact-one! (get-state) host
                            {:op op :prefix p :iri iri
                             :context (ctx-now) :at (at-now line) :how (ns-how) :by (ns-by by)})))
         emit-shape-kv!
         (fn emit-shape-kv! [line by subj salt [pred-str v]]
           (cond
             (and (map? v) (contains? v :kimun/shape-map))
             (let [b {:term (str "_" (gate/sha256-hex20 (str salt "\n" pred-str "\n" (pr-str v))))}]
               (assert-fn line pred-str subj b by)
               (doseq [[i pair] (map-indexed vector (:kimun/shape-map v))]
                 (emit-shape-kv! line by b (str salt "/" i) pair)))

             (and (vector? v) (seq v) (every? #(and (map? %) (contains? % :kimun/shape-map)) v))
             (doseq [[i m] (map-indexed vector v)
                     :let [b {:term (str "_" (gate/sha256-hex20 (str salt "\n" pred-str "\n" i "\n" (pr-str m))))}]]
               (assert-fn line pred-str subj b by)
               (doseq [[j pair] (map-indexed vector (:kimun/shape-map m))]
                 (emit-shape-kv! line by b (str salt "/" i "/" j) pair)))

             :else
             (assert-fn line pred-str subj v by)))
         node-shape-fn
         (fn [line shape-val kvs & [by]]
           (ensure-writable!)
           (let [s-node (node-of shape-val)
                 root-p (assert-fn line "vocab.rdf/type" s-node {:term "vocab.sh/NodeShape"} by)]
             (doseq [[i pair] (map-indexed vector kvs)]
               (emit-shape-kv! line by s-node (str (:id root-p) "/" i) pair))
             root-p))
         expand-node-shape
         (fn [ns-sym referred-helpers form env args resolver]
           (let [line (or (:line (meta form)) 0)
                 opts (session-resolve-opts ns-sym referred-helpers reserved-syms active-scope active-aliases active-canon active-shape-aliases (:db @(get-state)) false)]
             (when-not (= 2 (count args))
               (err/raise :session/arity (str "`sh/NodeShape` takes 2 arguments (shape spec-map), got " (count args))
                          {:arity (count args) :line line}))
             (let [[s-sym spec] args]
               (when-not (map? spec)
                 (err/raise :session/invalid-arg "`sh/NodeShape` second argument must be a map" {:got (pr-str spec) :line line}))
               (let [s-form (resolve/arg-form opts env resolver s-sym)
                     kvs (mapv (fn [[k v]]
                                 [(gate/expand-shape-key (:aliases opts) k)
                                  (resolve/expand-shape-val opts env resolver v)])
                               spec)]
                 (list 'kimun.session.impl/node-shape line s-form kvs (form-by form))))))
         expand-store-ns
         (fn [fn-sym form args]
           (let [line (or (:line (meta form)) 0)]
             (when-not (= 2 (count args))
               (err/raise :session/arity "`store-namespace`/`store-link` takes 2 arguments (prefix {:iri ...})" {:arity (count args) :line line}))
             (let [[p opts] args
                   p-form (if (symbol? p) (list 'quote p) p)]
               (list fn-sym line p-form opts (form-by form)))))
        expand-def-view
        (fn [ns-sym referred-helpers form env args resolver]
          (let [line (or (:line (meta form)) 0)
                opts (session-resolve-opts ns-sym referred-helpers reserved-syms active-scope active-aliases active-canon active-shape-aliases (:db @(get-state)) false)]
            (when-not (= 3 (count args))
              (err/raise :session/arity "`def-view` takes 3 arguments (name doc spec)" {:arity (count args) :line line}))
            (list 'kimun.session.impl/def-view
                  line
                  (resolve/name-arg-form opts env resolver (first args))
                  (second args)
                  (nth args 2)
                  (form-by form))))
        expand-def-projection
        (fn [ns-sym referred-helpers form env args resolver]
          (let [line (or (:line (meta form)) 0)
                opts (session-resolve-opts ns-sym referred-helpers reserved-syms active-scope active-aliases active-canon active-shape-aliases (:db @(get-state)) false)]
            (when-not (= 3 (count args))
              (err/raise :session/arity "`def-projection` takes 3 arguments (name doc spec)" {:arity (count args) :line line}))
            (list 'kimun.session.impl/def-projection
                  line
                  (resolve/name-arg-form opts env resolver (first args))
                  (second args)
                  (resolve/expand-projection-spec opts env resolver (nth args 2))
                  (form-by form))))
        expand-def-plugin
        (fn [ns-sym referred-helpers form env args resolver]
          (let [line (or (:line (meta form)) 0)
                opts (session-resolve-opts ns-sym referred-helpers reserved-syms active-scope active-aliases active-canon active-shape-aliases (:db @(get-state)) false)]
            (when-not (= 2 (count args))
              (err/raise :session/arity "`def-plugin` takes 2 arguments (name spec)" {:arity (count args) :line line}))
            (list 'kimun.session.impl/def-plugin
                  line
                  (resolve/name-arg-form opts env resolver (first args))
                  (second args)
                  (form-by form))))
        expand-def-hook
        (fn [ns-sym referred-helpers form env args resolver]
          (let [line (or (:line (meta form)) 0)
                opts (session-resolve-opts ns-sym referred-helpers reserved-syms active-scope active-aliases active-canon active-shape-aliases (:db @(get-state)) false)]
            (when-not (= 3 (count args))
              (err/raise :session/arity "`def-hook` takes 3 arguments (name doc spec)" {:arity (count args) :line line}))
            (list 'kimun.session.impl/def-hook
                  line
                  (resolve/name-arg-form opts env resolver (first args))
                  (second args)
                  (quote-hook-when (nth args 2))
                  (form-by form))))
        expand-def-cmd
        (fn [ns-sym referred-helpers form env args resolver]
          (let [line (or (:line (meta form)) 0)
                opts (session-resolve-opts ns-sym referred-helpers reserved-syms active-scope active-aliases active-canon active-shape-aliases (:db @(get-state)) false)
                n (count args)]
            (when-not (<= 2 n 4)
              (err/raise :session/arity "`def-command` takes 2 to 4 arguments" {:arity n :line line}))
            (let [qargs (case n
                          2 [(resolve/name-arg-form opts env resolver (first args)) (second args)]
                          3 [(resolve/name-arg-form opts env resolver (first args))
                             (resolve/name-arg-form opts env resolver (second args))
                             (nth args 2)]
                          4 [(resolve/name-arg-form opts env resolver (first args))
                             (resolve/name-arg-form opts env resolver (second args))
                             (nth args 2)
                             (nth args 3)])]
              (list 'kimun.session.impl/def-command line qargs (form-by form)))))
        quote-datalog-arg
        (fn [a]
          (cond
            (and (vector? a) (some #{:find} a))
            (list 'quote a)

            (and (vector? a) (seq a) (vector? (first a)) (seq? (ffirst a)))
            (list 'quote a)

            :else a))
        quote-q-arg
        (fn [env a]
          (if (map? a)
            (let [qsym (fn [x] (if (and (symbol? x) (not (contains? env x))) (list 'quote x) x))]
              (cond-> a
                (symbol? (:vocab a)) (update :vocab qsym)
                (symbol? (:r a)) (update :r qsym)
                (symbol? (:context a)) (update :context qsym)
                (vector? (:requires a)) (update :requires #(mapv qsym %))))
            (quote-datalog-arg a)))
        expand-q
        (fn [env args]
          (if (empty? args)
            (list 'kimun.session.impl/q)
            (list* 'kimun.session.impl/q (map #(quote-q-arg env %) args))))
        expand-d-q
        (fn [args]
          (list* 'kimun.session.impl/d-q (map quote-datalog-arg args)))
        expand-d-pull
        (fn [args]
          (let [[pat eid] args
                qpat (if (and (vector? pat) (some #{'*} pat))
                       (list 'quote pat)
                       pat)]
            (list 'kimun.session.impl/d-pull qpat eid)))
        q-dispatch
        (fn
          ([] (db/q (:db @(get-state)) nil))
          ([pattern & inputs]
           (let [{:keys [db engine]} @(get-state)]
             (if (and (vector? pattern) (some #{:find} pattern))
               (if engine
                 (engine/query-engine engine pattern inputs)
                 (apply datalog/datalog-q db pattern inputs))
               (db/q db (resolve/resolve-query-pattern db @active-scope pattern))))))
        d-q-fn
        (fn [query & inputs]
          (let [{:keys [db engine]} @(get-state)]
            (if engine
              (engine/query-engine engine query inputs)
              (apply datalog/datalog-q db query inputs))))
        d-pull-fn
        (fn [pattern eid]
          (let [{:keys [db engine]} @(get-state)]
            (if engine
              (engine/pull-engine engine pattern eid)
              (datalog/db-pull db pattern eid))))
        d-schema-fn
        (fn []
          (if-let [eng (:engine @(get-state))]
            (engine/engine-schema eng)
            datalog/kimun-schema))
        d-backend-fn
        (fn []
          (if-let [eng (:engine @(get-state))]
            (engine/engine-kind eng)
            :memory))
        d-transact-fn
        (fn [tx]
          (ensure-writable!)
          (let [cur-st (get-state)
                items (vec tx)
                eng (:engine @cur-st)
                kind (if eng (engine/engine-kind eng) :memory)]
            (if (and (seq items) (every? #(and (map? %) (contains? % :op)) items))
              (let [{:keys [db]} (swap! cur-st update :db #(db/transact % host items))]
                (sync-engine! eng db {})
                {:backend kind
                 :propositions (count (:propositions db))})
              (if eng
                (engine/transact-raw! eng items)
                (err/raise :session/invalid-arg
                           "in-memory `d-transact!` expects kernel op maps `{:op ...}`"
                           {:tx tx})))))]
    {'assert            assert-fn
     'def-relation      def-rel-fn
     'def-type          def-type-fn
     'type-of           type-of-fn
     'def-plugin        def-plugin-fn
     'def-view          def-view-fn
     'def-projection    def-proj-fn
     'def-hook          def-hook-fn
     'def-command       def-cmd-fn
     'q                 q-dispatch
     'd-q               d-q-fn
     'd-pull            d-pull-fn
     'store-namespace       (fn [line p opts & [by]] (store-ns-fn :def-store-namespace line p opts by))
     'store-link            (fn [line p opts & [by]] (store-ns-fn :def-store-link line p opts by))
     'd-schema              d-schema-fn
     'd-backend             d-backend-fn
     'd-transact!           d-transact-fn
     'expand-rel            expand-rel
     'expand-rel-as         expand-rel-as
     'ambiguous-name        (fn [form sym-str cands]
                              (err/raise :declare/ambiguous-name
                                         (str "ambiguous unqualified name `" sym-str "` in context `" (ctx-now) "`: defined in "
                                              (str/join ", " cands) "; qualify with a prefix or set {:vocab ...}")
                                         {:symbol sym-str :context (ctx-now) :candidates cands :line (or (:line (meta form)) 0)}))
     'ambiguous-prefix      (fn [form prefix sym-str cands]
                              (err/raise :declare/ambiguous-prefix
                                         (str "ambiguous prefix `" prefix "` in context `" (ctx-now) "`: matches "
                                              (str/join ", " cands) "; add an explicit `:as` alias")
                                         {:prefix prefix :symbol sym-str :context (ctx-now) :candidates cands :line (or (:line (meta form)) 0)}))
     'expand-def-rel        expand-def-rel
     'expand-assert         expand-assert
     'expand-def-type       expand-def-type
     'expand-type-of        expand-type-of
     'expand-def-plugin     expand-def-plugin
     'expand-def-view       expand-def-view
     'expand-def-projection expand-def-projection
     'expand-def-hook       expand-def-hook
     'expand-def-cmd        expand-def-cmd
     'expand-store-namespace (fn [form args] (expand-store-ns 'kimun.session.impl/store-namespace form args))
     'expand-store-link     (fn [form args] (expand-store-ns 'kimun.session.impl/store-link form args))
     'node-shape            node-shape-fn
     'expand-node-shape     expand-node-shape
     'expand-q              (fn [env args] (expand-q env args))
     'expand-d-q        expand-d-q
     'expand-d-pull     expand-d-pull})))

(defn- query-fns
  "Builds read-only DB query and node constructor functions bound to `state`.
   `state` may be an atom or a zero-arg thunk returning the active state atom."
  [state]
  (let [get-state (if (fn? state) state (constantly state))]
    {'at         (fn [path & locator]
                   (when-not (string? path)
                     (err/raise :session/invalid-arg "`at` needs a string path" {:path path}))
                   {:anchor {:path path :locator (vec locator)}})
     'files      (fn [pattern]
                   (when-not (and (string? pattern) (not (str/blank? pattern)))
                     (err/raise :session/invalid-arg "`files` needs a non-empty string pattern" {:pattern pattern}))
                   {:files pattern})
     'generated  (fn ([path] {:generated {:path (str path)}})
                   ([path _recipe] {:generated {:path (str path)}})
                   ;; generation by members (declare, 2026-12-15): the files node
                   ;; arrives evaluated as {:files pattern}
                   ([files-node _path-fn _recipe] {:generated {:path-pattern (str (:files files-node))}}))
     'reading    (fn [_conjunto _reader] nil)
     'd-schema   (fn [] (if-let [eng (:engine @(get-state))] (engine/engine-schema eng) datalog/kimun-schema))
     'd-backend  (fn [] (if-let [eng (:engine @(get-state))] (engine/engine-kind eng) :memory))
     'd-transact! (fn [tx]
                    (throw (ex-info "d-transact! must be invoked through session impl" {:tx tx})))
     'about      (fn ([target] (db/about (:db @(get-state)) (if (symbol? target) (str target) target)))
                   ([target opts] (db/about (:db @(get-state)) (if (symbol? target) (str target) target) opts)))
     'about-path (fn [path] (db/about-path (:db @(get-state)) path match-glob?))
     'terms      (fn [] (db/terms (:db @(get-state))))
     'typed      (fn ([] (db/typed-nodes (:db @(get-state))))
                   ([opts] (db/typed-nodes (:db @(get-state)) opts)))
     'types      (fn [] (db/types (:db @(get-state))))
     'plugins    (fn [] (db/plugins (:db @(get-state))))
     'commands   (fn ([] (db/commands (:db @(get-state))))
                   ([plugin] (db/commands (:db @(get-state)) plugin)))
     'relations  (fn [] (db/relations (:db @(get-state))))
     'views      (fn [] (db/views (:db @(get-state))))
     'projections (fn [] (db/projections (:db @(get-state))))
     'shape-violations (fn ([ctx] (if *shape-violations-fn* (*shape-violations-fn* ctx nil) []))
                         ([ctx shape-name] (if *shape-violations-fn* (*shape-violations-fn* ctx shape-name) [])))
     'declaration-errors (fn [] (vec (or (:declaration-errors @(get-state)) [])))
     'scxml-machines (fn [] (scxml/machines (:db @(get-state))))
     'scxml-current-state (fn [machine subject] (scxml/current-state (:db @(get-state)) machine subject))
     'scxml-transition (fn
                         ([machine subject event] (scxml/transition (:db @(get-state)) machine subject event))
                         ([machine subject event opts] (scxml/transition (:db @(get-state)) machine subject event opts)))
     'scxml-on-retract (fn [machine subject] (scxml/on-retract (:db @(get-state)) machine subject))
     'scxml-undo (fn [machine subject] (scxml/undo (:db @(get-state)) machine subject))
     'scxml-check-change (fn
                           ([] (scxml/check-changes (:db @(get-state))))
                           ([prop-or-id] (scxml/check-change (:db @(get-state)) prop-or-id)))
     'summary    (fn [] (db/summary (:db @(get-state))))
     'help       (fn [] repl/help-entries)}))

(defn- vocab-macros-src
  "SCI source registering DSL macros in `ns-sym`."
  [ns-sym referred-helpers]
  (str/join
   "\n"
   [(str "(defmacro def-relation [& args] (kimun.session.impl/expand-def-rel '" ns-sym " '" (pr-str referred-helpers) " &form &env args resolve))")
    (str "(defmacro relation [& args] (kimun.session.impl/expand-def-rel '" ns-sym " '" (pr-str referred-helpers) " &form &env args resolve))")
    (str "(defmacro assert-prop [& args] (kimun.session.impl/expand-assert '" ns-sym " '" (pr-str referred-helpers) " &form &env args resolve))")
    (str "(defmacro def-type [& args] (kimun.session.impl/expand-def-type '" ns-sym " '" (pr-str referred-helpers) " &form &env args resolve))")
    (str "(defmacro type-of [& args] (kimun.session.impl/expand-type-of '" ns-sym " '" (pr-str referred-helpers) " &form &env args resolve))")
    (str "(defmacro def-plugin [& args] (kimun.session.impl/expand-def-plugin '" ns-sym " '" (pr-str referred-helpers) " &form &env args resolve))")
    (str "(defmacro def-view [& args] (kimun.session.impl/expand-def-view '" ns-sym " '" (pr-str referred-helpers) " &form &env args resolve))")
    (str "(defmacro def-projection [& args] (kimun.session.impl/expand-def-projection '" ns-sym " '" (pr-str referred-helpers) " &form &env args resolve))")
    (str "(defmacro def-command [& args] (kimun.session.impl/expand-def-cmd '" ns-sym " '" (pr-str referred-helpers) " &form &env args resolve))")
    (str "(defmacro def-hook [& args] (kimun.session.impl/expand-def-hook '" ns-sym " '" (pr-str referred-helpers) " &form &env args resolve))")
    "(defmacro store-namespace [& args] (kimun.session.impl/expand-store-namespace &form args))"
    "(defmacro store-link [& args] (kimun.session.impl/expand-store-link &form args))"
    "(defmacro q [& args] (kimun.session.impl/expand-q &env args))"
    "(defmacro d-q [& args] (kimun.session.impl/expand-d-q args))"
    "(defmacro d-pull [& args] (kimun.session.impl/expand-d-pull args))"]))

(defn- make-sci-session
  "Creates the pinned `sci` context and namespace for interactive `eval!`."
  [state host active-ctx active-at extra-fns allow-writes?]
  (let [ns-sym 'kimun.session
        extra-m (or extra-fns {})
        impl (session-impl-fns state host active-ctx active-at false (set (keys extra-m)) allow-writes?)
        q-fns (merge extra-m (query-fns state) {'d-transact! (get impl 'd-transact!)})
        ctx (sci/init {:classes {:allow []}
                       :readers literal/tag-reader
                       :deny gate/denied-symbols
                       :namespaces {ns-sym q-fns
                                    'kimun.session.impl impl}})
        eval-ns (sci/create-ns ns-sym nil)]
    (sci/eval-string+ ctx (vocab-macros-src ns-sym #{}) {:ns eval-ns})
    {:ctx ctx :eval-ns eval-ns :ns-sym ns-sym}))

(defn- load-base-plugins!
  "Registers initial `:base-plugins` descriptors and handlers into `state`."
  [state host base-plugins]
  (doseq [p base-plugins]
    (let [p-name (name-str (:name p) "plugin name")
          p-spec (or (:spec p) (dissoc p :name :commands))
          _ (transact-one! state host {:op :def-plugin :name p-name :spec p-spec :context "base" :at nil})
          cmds (if (map? (:commands p))
                 (for [[k v] (:commands p)] (assoc v :name (or (:name v) k)))
                 (:commands p))]
      (doseq [c cmds]
        (let [c-name (name-str (:name c) "command name")
              c-spec (or (:spec c) (dissoc c :name :handler))
              handler (or (:handler c) (:handler c-spec))]
          (transact-one! state host {:op :def-command :plugin p-name :name c-name :spec c-spec :context "base" :at nil})
          (when (fn? handler)
            (swap! state assoc-in [:handlers (str p-name "/" c-name)] handler)))))))

(declare eval! load-sources!)

(defn- include-file-sources
  "Splits `:include-files` relative to `root` into `{:sources [...] :missing [...]}`
   so existing files are loaded and missing ones become `:include/missing` findings."
  [root include-files]
  (if (and root (seq include-files))
    (reduce (fn [acc f]
              (let [p (if (fs/absolute? f) (fs/path f) (fs/path root f))]
                (if (fs/regular-file? p)
                  (update acc :sources conj {:file (str f) :text (slurp (str p))})
                  (update acc :missing conj {:kind :include/missing
                                             :file (str f)
                                             :line 0
                                             :message (str "included file not found: " f)
                                             :data {:file (str f)}}))))
            {:sources [] :missing []}
            include-files)
    {:sources [] :missing []}))

(defn- populate-state!
  "Populates `target-state` atom with `base-plugins`, `sources`, `include-files`,
   `post-source-ops`, and optional `post-db-fn` under `host`. When `:tolerant?`
   is true, broken/missing files are isolated in `:declaration-errors`."
  [target-state host root extra-m {:keys [base-plugins sources include-files post-source-ops post-db-fn tolerant? live-state]}]
  (let [target-session {:state target-state :live-state (or live-state target-state) :host host :extra-fns extra-m}
        opts {:tolerant? (boolean tolerant?)}]
    (swap! target-state assoc :declaration-errors [])
    (when (seq base-plugins)
      (load-base-plugins! target-state host base-plugins))
    (when (seq sources)
      (load-sources! target-session sources opts))
    (let [{inc-sources :sources inc-missing :missing} (include-file-sources root include-files)]
      (when (and tolerant? (seq inc-missing))
        (swap! target-state update :declaration-errors (fnil into []) inc-missing))
      (when (and (not tolerant?) (seq inc-missing))
        (let [m (first inc-missing)]
          (err/raise :include/missing (:message m) (:data m))))
      (when (seq inc-sources)
        (load-sources! target-session inc-sources opts)))
    (when (or (seq sources) (seq include-files))
      (when-let [h-ops (seq (hierarchy/calculated-ops (:db @target-state)))]
        (swap! target-state update :db #(db/transact % host h-ops))))
    (when (seq post-source-ops)
      (swap! target-state update :db #(db/transact % host post-source-ops)))
    (when post-db-fn
      (when-let [{:keys [ops state-extra]} (post-db-fn (:db @target-state))]
        (when (seq ops)
          (swap! target-state update :db #(db/transact % host ops)))
        (when (seq state-extra)
          (swap! target-state merge state-extra))))))

(defn- resolve-engine
  "Selects and opens an `EngineStore` for `session/open` from `:engine`,
   `:engine-kind`, `:datalevin-dir`, or `:backend` (`:memory`, `:datalevin`, `:auto`)."
  [host {:keys [engine engine-kind datalevin-dir backend]}]
  (let [eff-kind (or engine-kind
                     (when (some? datalevin-dir) :datalevin)
                     backend
                     :memory)
        eng (cond
              engine engine
              (or (= :datalevin eff-kind)
                  (and (= :auto eff-kind) (engine/datalevin-available?)))
              (engine/make-datalevin-engine {:dir datalevin-dir :host host})
              :else
              (engine/make-memory-engine host))]
    (engine/open-warm! eng (when datalevin-dir {:dir (str datalevin-dir)}))))

(defn- hydrate-closures!
  "Registers runtime handler and hook closures into `state` from `base-plugins`
   and `sources` without overwriting pre-hydrated `hydrated-db` propositions."
  [state host root extra-m base-plugins sources include-files hydrated-db tolerant?]
  (let [base-staging (atom {:db (db/empty-db) :handlers {} :hook-fns {} :engine nil :declaration-errors []})]
    (when (seq base-plugins)
      (load-base-plugins! base-staging host base-plugins))
    (swap! state update :handlers merge (:handlers @base-staging))
    (let [{inc-missing :missing} (include-file-sources root include-files)
          _ (when (and tolerant? (seq inc-missing))
              (swap! state update :declaration-errors (fnil into []) inc-missing))
          needs-source-fns? (and (seq sources)
                                 (or (seq (:hooks hydrated-db))
                                     (some #(not= "base" (:context (val %))) (:commands hydrated-db))))]
      (when needs-source-fns?
        (let [src-staging (atom {:db (:db @base-staging) :handlers {} :hook-fns {} :engine nil :declaration-errors []})]
          (load-sources! {:state src-staging :live-state state :host host :extra-fns extra-m}
                         sources
                         {:tolerant? (boolean tolerant?)})
          (swap! state (fn [s]
                         (-> s
                             (update :handlers merge (:handlers @src-staging))
                             (update :hook-fns merge (:hook-fns @src-staging))
                             (update :declaration-errors (fnil into []) (:declaration-errors @src-staging))))))))))

(defn open
  "Creates a live stateful Kernel REPL session holding an isolated state atom
   and pinned `sci` context. `opts`: `:host`, `:root`, `:base-plugins`,
   `:sources`, `:include-files`, `:post-source-ops`, `:post-db-fn`, `:extra-fns`
   (symbol->fn map merged into `kimun.session`), `:allow-writes?` (default true),
   `:tolerant?` (default false — isolate broken declarations and missing
   `:include-files` into `:declaration-errors`), `:engine` (`EngineStore`),
   `:engine-kind` (`:memory` default, `:datalevin`, `:auto`), `:datalevin-dir`,
   `:backend`, `:hydrated-db`, `:watermark`, `:skip-sync?`."
  ([] (open {}))
  ([{:keys [host root base-plugins sources include-files post-source-ops post-db-fn
            extra-fns allow-writes? datalevin-dir backend engine engine-kind
            hydrated-db watermark skip-sync? state-extra tolerant?]
     :or {allow-writes? true tolerant? false}
     :as opts}]
   (let [h (or host host-default/host)
         extra-m (or extra-fns {})
         eng (resolve-engine h opts)
         state (atom (cond-> {:db (or hydrated-db (db/empty-db))
                              :handlers {}
                              :hook-fns {}
                              :declaration-errors []
                              :tolerant? (boolean tolerant?)
                              :engine (when hydrated-db eng)
                              :datalevin-dir (when datalevin-dir (str datalevin-dir))}
                       (seq state-extra) (merge state-extra)))
         active-ctx (atom "kimun.session")
         active-at (atom nil)
         {:keys [ctx eval-ns ns-sym]} (make-sci-session state h active-ctx active-at extra-m (boolean allow-writes?))
         session {:state state
                  :host h
                  :root root
                  :base-plugins (vec base-plugins)
                  :extra-fns extra-m
                  :ctx ctx
                  :eval-ns eval-ns
                  :ns-sym ns-sym
                  :active-ctx active-ctx
                  :active-at active-at}]
     (if hydrated-db
       (hydrate-closures! state h root extra-m base-plugins sources include-files hydrated-db (boolean tolerant?))
       (populate-state! state h root extra-m
                        {:base-plugins base-plugins
                         :sources sources
                         :include-files include-files
                         :post-source-ops post-source-ops
                         :post-db-fn post-db-fn
                         :tolerant? (boolean tolerant?)}))
     (when-not hydrated-db
       (swap! state assoc :engine eng))
     (when (and eng (or (not skip-sync?) (= :memory (engine/engine-kind eng))))
       (sync-engine! eng (:db @state) (cond-> {:full-sync? true}
                                        watermark (assoc :watermark watermark))))
     session)))

(defn reload!
  "Rebuilds the kernel DB and handlers of live `session` from its stored
   `:base-plugins` plus new `:sources`, `:include-files`, `:post-source-ops`, and
   `:post-db-fn`, syncing the attached `EngineStore` and keeping interactive
   session vars intact."
  ([session] (reload! session {}))
  ([{:keys [state host root base-plugins extra-fns]} opts]
   (let [tol? (if (contains? opts :tolerant?) (boolean (:tolerant? opts)) (boolean (:tolerant? @state)))
         staging (atom {:db (db/empty-db) :handlers {} :hook-fns {} :engine nil :declaration-errors [] :tolerant? tol?})]
     (populate-state! staging host root extra-fns
                      (assoc opts :base-plugins base-plugins :tolerant? tol? :live-state state))
     (let [{:keys [db engine]}
           (swap! state assoc
                  :db (:db @staging)
                  :handlers (:handlers @staging)
                  :hook-fns (:hook-fns @staging)
                  :declaration-errors (:declaration-errors @staging)
                  :projection-report (:projection-report @staging))]
       (sync-engine! engine db {:full-sync? true})
       (db/summary db)))))

(defn close!
  "Closes any attached `EngineStore` connection/handles on `session`."
  [session]
  (when-let [eng (:engine @(:state session))]
    (engine/close-engine! eng)
    (swap! (:state session) assoc :engine nil))
  nil)

(defn snapshot
  "Returns a pure immutable snapshot `{:db db :handlers #{cmd-keys}
   :declaration-errors [...]}` of `session`."
  [session]
  (let [{:keys [db handlers declaration-errors]} @(:state session)]
    {:db db
     :handlers (into #{} (keys handlers))
     :declaration-errors (vec (or declaration-errors []))}))

(defn- unwrap-error
  "Re-throws domain `:db/*`, `:repl/*`, `:session/*`, `:datalog/*`, `:datalevin/*`,
   `:eval/*`, `:path/*`, `:file/*`, `:author/*`, `:authoring/*`, `:declare/*`, `:cli/*`,
   `:types/*`, `:plugins/*`, `:ref/*`, `:view/*`, `:notation/*`, `:export/*`, `:support/*`, `:action/*`, `:graph/*`, `:semantic/*` or `:edit/*` ex-info if present in cause chain, otherwise
   raises `:session/eval` or `:session/syntax`."
  [e]
  (let [domain (loop [x e]
                 (cond
                   (nil? x) nil
                   (some-> (ex-data x) :type namespace
                           (#{"db" "repl" "session" "datalog" "datalevin"
                              "eval" "path" "file" "author" "authoring" "declare"
                              "cli" "types" "plugins" "ref" "view" "projection" "notation" "export" "support"
                              "action" "graph" "semantic" "edit" "persist"})) x
                   :else (recur (ex-cause x))))]
    (if domain
      (throw domain)
      (let [d (ex-data e)
            parse? (or (= "parse" (:phase d))
                       (= :sci.error/parse (:type d))
                       (= "edamame" (some-> (:type d) namespace)))]
        (err/raise (if parse? :session/syntax :session/eval)
                   (or (ex-message e) (str (class e)))
                   (select-keys (or d {}) [:line :column]))))))

(defn eval!
  "Evaluates Clojure S-expressions `code-or-form` (string or form) in the
   pinned `sci` context of `session`, updating `:db` and `:handlers` on every
   transaction. Returns `{:value v :db db}`."
  ([session code-or-form] (eval! session code-or-form {}))
  ([{:keys [state ctx eval-ns active-ctx active-at]} code-or-form {:keys [context at]}]
   (let [code (if (string? code-or-form) code-or-form (pr-str code-or-form))
         prev-ctx @active-ctx
         prev-at @active-at]
     (try
       (reset! active-ctx (or context "kimun.session"))
       (reset! active-at at)
       (let [res (sci/eval-string+ ctx code {:ns eval-ns})]
         {:value (:val res)
          :db (:db @state)})
       (catch Throwable e
         (unwrap-error e))
       (finally
         (reset! active-ctx prev-ctx)
         (reset! active-at prev-at))))))

(defn- parse-ns-header
  "Parses `(ns ctx (:require ...))` from source `text` for dependency ordering,
   and `:iri`, `:how`, `:by` from its attribute map (or metadata), plus `:as` aliases."
  [file text]
  (let [scan-ctx (sci/init {:readers literal/tag-reader})
        rdr (sci/reader (str text))
        eof (Object.)
        first-form (try (sci/parse-next scan-ctx rdr {:eof eof :location? (fn [_] true)})
                        (catch Exception e
                          (err/raise :session/syntax
                                     (str file ": " (ex-message e))
                                     {:file file :line (:line (ex-data e))})))]
    (when-not (and (not (identical? first-form eof))
                   (seq? first-form)
                   (= 'ns (first first-form))
                   (symbol? (second first-form)))
      (err/raise :session/source-error
                 (str file ": first form must be (ns context.name)")
                 {:file file}))
    (let [ctx-sym (second first-form)
          after (drop 2 first-form)
          attr (first (drop-while string? (take 2 after)))
          attr-map (when (map? attr) attr)
          vocab (:vocab attr-map)
          _ (when (and (contains? attr-map :vocab) (not (and (symbol? vocab) (nil? (namespace vocab)))))
              (err/raise :declare/ns-clauses
                         (str file ": :vocab must be a plain context symbol, got " (pr-str vocab))
                         {:file file}))
          reqs (vec (for [c after
                          :when (and (seq? c) (= :require (first c)))
                          spec (rest c)]
                      (cond
                        (symbol? spec) {:context spec :refer []}
                        (and (vector? spec) (symbol? (first spec)))
                        (let [opts (apply hash-map (rest spec))]
                          {:context (first spec) :as (:as opts) :refer (vec (or (:refer opts) []))})
                        :else
                        (err/raise :session/source-error
                                   (str file ": unsupported :require spec " (pr-str spec))
                                   {:file file}))))
          ;; stdlib requires are namespace imports for sci, not required contexts
          ;; (same partition as kimun.declare ns-info; tutor_apoe alert 2026-12-15)
          reqs (vec (remove #(let [n (str (:context %))]
                                (or (#{"clojure" "sci" "kimun.declare"} n)
                                    (str/starts-with? n "clojure.")
                                    (str/starts-with? n "sci.")
                                    (str/starts-with? n "kimun.declare.")))
                              reqs))
          reqs (if (and vocab (not (some #(= vocab (:context %)) reqs)))
                 (conj reqs {:context vocab :refer []})
                 reqs)]
      {:context ctx-sym
       :requires reqs
       :how (:how attr-map)
       :by (:by attr-map)
       :vocab vocab
       :default-prefix (:default-prefix attr-map)
       ;; the namespace IRI of the context: (ns vocab.prov {:iri "…"}) or ^{:iri "…"} on the name
       :iri (or (:iri attr-map) (:iri (meta ctx-sym)))})))

(defn- scan-vocab-rel-forms
  "Extracts top-level `(relation r doc opts?)` descriptors from `vocab.*` text."
  [text]
  (let [scan-ctx (sci/init {:readers literal/tag-reader})
        rdr (sci/reader (str text))
        eof (Object.)]
    (loop [out []]
      (let [form (sci/parse-next scan-ctx rdr {:eof eof :location? (fn [_] true)})]
        (if (identical? form eof)
          out
          (if (and (seq? form) (= 'relation (first form)) (symbol? (second form)))
            (let [[_ r doc opts] form
                  m (meta form)]
              (recur (conj out {:relation (str r)
                                :doc doc
                                :kind (if (and (map? opts) (contains? opts :kind)) (:kind opts) :property)
                                :line (or (:line m) 1)
                                :by (:by m)})))
            (recur out)))))))

(defn- canon-rel-prelude
  "SCI source defining direct macros for `vocab.canon` relations inside a user ns."
  [canon-rels]
  (str/join
   "\n"
   (map (fn [r]
          (str "(defmacro " r " [& args] (kimun.session.impl/expand-rel 'vocab.canon #{} 'vocab.canon/" r " &form &env args resolve))"))
        (sort canon-rels))))

(defn- resolve-vocab-closure
  "Transitively loads missing `vocab.*` sources starting from seed context symbols `reqs`
   plus pre-loaded `init-by-ctx`. Returns `{:by-ctx :vocab}`."
  [init-by-ctx reqs]
  (let [all-by-ctx (loop [m init-by-ctx
                          q (vec reqs)]
                     (if (empty? q)
                       m
                       (let [req (peek q)
                             q' (pop q)]
                         (if (contains? m req)
                           (recur m q')
                           (if-let [{:keys [file text]} (gate/load-vocab-source req)]
                             (let [info (parse-ns-header file text)
                                   entry {:file file :text text :info info}]
                               (recur (assoc m req entry)
                                      (into q' (map :context (:requires info)))))
                             (recur m q'))))))]
    (doseq [{:keys [file info]} (vals all-by-ctx), {:keys [context]} (:requires info)]
      (when-not (contains? all-by-ctx context)
        (err/raise :session/source-error
                   (str file ": unknown required context `" context "`")
                   {:file file :context (str context)})))
    {:by-ctx all-by-ctx
     :vocab (->> (vals all-by-ctx)
                 (filter #(gate/vocab-context? (get-in % [:info :context])))
                 (sort-by #(str (get-in % [:info :context])))
                 vec)}))

(defn- resolve-source-entries
  "Checks duplicate contexts among `entries`, transitively loads any missing
   `vocab.*` sources (including `vocab.canon` when bare canonical names are used)
   from classpath resources, and validates all `:requires`."
  [entries]
  (let [init-by-ctx (reduce (fn [m {:keys [file info] :as entry}]
                              (let [c (:context info)]
                                (when-let [other (get m c)]
                                  (err/raise :session/source-error
                                             (str file ": duplicate context `" c "` (also in " (:file other) ")")
                                             {:file file :other (:file other) :context (str c)}))
                                (assoc m c entry)))
                            {} entries)
        canon-needed? (some (fn [{:keys [text info]}]
                              (when-not (gate/vocab-context? (:context info))
                                (:uses-canon? (gate/scan-canon-usage text))))
                            entries)
        seed-reqs (cond-> (into [] (mapcat #(map :context (get-in % [:info :requires]))) entries)
                    canon-needed? (conj 'vocab.canon))
        {:keys [by-ctx vocab]} (resolve-vocab-closure init-by-ctx seed-reqs)]
    {:by-ctx by-ctx
     :vocab vocab
     :user (vec (remove #(gate/vocab-context? (get-in % [:info :context])) entries))}))

(defn- topo-order
  "Orders non-vocab source entries by `:requires`, checking cycles while treating
   `vocab.*` contexts as already resolved."
  [by-ctx user-entries]
  (letfn [(visit [{:keys [seen] :as acc} path {:keys [file info] :as entry}]
            (let [c (:context info)]
              (cond
                (gate/vocab-context? c) acc
                (contains? seen c) acc
                (some #{c} path)
                (err/raise :session/source-error
                           (str file ": require cycle on `" c "`")
                           {:file file :cycle (mapv str (conj path c))})
                :else
                (let [acc' (reduce (fn [a {:keys [context]}]
                                     (if (gate/vocab-context? context)
                                       a
                                       (visit a (conj path c) (get by-ctx context))))
                                   acc
                                   (:requires info))]
                  (-> acc' (update :seen conj c) (update :out conj entry))))))]
    (:out (reduce #(visit %1 [] %2) {:seen #{} :out []} user-entries))))

(defn- imported-rel-prelude
  "SCI source defining relation macros (plus `vocab.sh/NodeShape`) for imported context `c`."
  [c rel-names]
  (let [rel-lines (map (fn [r]
                         (str "(defmacro " r " [& args] (kimun.session.impl/expand-rel '" c " #{} '" c "/" r " &form &env args resolve))"))
                       rel-names)
        sh-line (when (= 'vocab.sh c)
                  ["(defmacro NodeShape [& args] (kimun.session.impl/expand-node-shape '" c " #{} &form &env args resolve))"])]
    (str/join "\n" (concat rel-lines sh-line))))

(defn- unwrap-domain
  "Returns the domain `ex-info` wrapped inside `e` without throwing."
  [e]
  (try
    (unwrap-error e)
    (catch Throwable u u)))

(def ^:private vocab-snapshot-cache*
  "In-process Merkle-keyed cache of evaluated `vocab.*` DB slices and exports."
  (atom {}))

(def ^:private vocab-snapshot-version
  "Format tag for persisted `vocab.*` Merkle snapshot files."
  "v1")

(defn- vocab-cache-dir
  "Directory holding gzipped `vocab.*` Merkle snapshot EDN files, or nil when disabled."
  []
  (when-not (= "1" (System/getenv "KIMUN_NO_VOCAB_CACHE"))
    (or (some-> (System/getenv "KIMUN_VOCAB_CACHE_DIR") not-empty)
        (str (fs/path (System/getProperty "user.home") ".cache" "kimun" (str "vocab-merkle-" vocab-snapshot-version))))))

(defn- vocab-merkle-key
  "Content-addressed Merkle key for `vocab` declaration entries."
  [host vocab]
  (let [entries (->> vocab
                     (map (fn [{:keys [file text info]}]
                            [(str file) (str (:context info)) (canon/digest host (str text))]))
                     (sort-by first)
                     vec)]
    (canon/digest host {:version vocab-snapshot-version :vocab entries})))

(defn- db->ctx-exports
  "Reconstructs `{ctx-sym {:helpers {} :relations #{...} :terms #{...}}}` for
   `vocab.*` contexts present in `db`."
  [db]
  (let [db-props (group-by :context (:propositions db))
        db-rels (group-by :context (vals (:relations db)))]
    (into {}
          (for [[c-str _] (db/contexts db)
                :when (str/starts-with? c-str "vocab.")
                :let [rel-m (into {} (map (fn [rel] [(:name rel) rel])) (get db-rels c-str))
                      terms (resolve/defined-terms-of c-str {:relations rel-m :propositions (get db-props c-str)})]]
            [(symbol c-str)
             {:helpers {}
              :relations (set (keys rel-m))
              :terms terms}]))))

(defn- read-vocab-snapshot-file
  "Reads a gzipped `vocab.*` snapshot map from `cache-file`, or nil on miss/corruption."
  [cache-file]
  (when (and cache-file (fs/regular-file? cache-file))
    (try
      (with-open [in (-> (fs/file cache-file) io/input-stream BufferedInputStream. GZIPInputStream. io/reader PushbackReader.)]
        (let [data (edn/read {:eof nil} in)]
          (when (and (map? data) (= vocab-snapshot-version (:version data)) (map? (:db data)))
            data)))
      (catch Throwable _ nil))))

(defn- write-vocab-snapshot-file!
  "Atomically persists `snapshot` as gzipped EDN at `cache-file`, ignoring IO errors."
  [cache-file snapshot]
  (when cache-file
    (try
      (let [parent (fs/parent cache-file)
            _ (fs/create-dirs parent)
            tmp (fs/path parent (str (fs/file-name cache-file) ".tmp-" (System/nanoTime)))]
        (try
          (with-open [out (-> (fs/file tmp) io/output-stream BufferedOutputStream. GZIPOutputStream. (io/writer :encoding "UTF-8"))]
            (.write out (pr-str snapshot)))
          (try
            (fs/move tmp cache-file {:replace-existing true :atomic-move true})
            (catch Exception _
              (fs/move tmp cache-file {:replace-existing true})))
          (finally
            (when (fs/exists? tmp)
              (fs/delete-if-exists tmp)))))
      (catch Throwable _ nil))))

(defn- load-or-build-vocab-snapshot!
  "Returns `{:db ... :ctx-exports ...}` for `vocab` using the in-memory and disk
   Merkle snapshot caches when enabled, else invoking `build-fn`."
  [host vocab build-fn]
  (if (= "1" (System/getenv "KIMUN_NO_VOCAB_CACHE"))
    (build-fn)
    (let [vkey (vocab-merkle-key host vocab)
          mem-hit (get @vocab-snapshot-cache* vkey)]
      (or mem-hit
          (let [cache-file (some-> (vocab-cache-dir) (fs/path (str vkey ".edn.gz")))]
            (if-let [disk-hit (read-vocab-snapshot-file cache-file)]
              (let [hydrated (assoc disk-hit :ctx-exports (or (:ctx-exports disk-hit) (db->ctx-exports (:db disk-hit))))]
                (swap! vocab-snapshot-cache* assoc vkey hydrated)
                hydrated)
              (let [built (build-fn)
                    to-save (assoc built :version vocab-snapshot-version)]
                (swap! vocab-snapshot-cache* assoc vkey to-save)
                (write-vocab-snapshot-file! cache-file to-save)
                to-save)))))))

(defn- eval-entries-into!
  "Evaluates `vocab` and ordered `user` entries into `staging` atom under `host`.
   When `{:tolerant? true}` is set, isolates per-file failures, rolls back only
   the failing file's staging state, blocks transitive `:require` dependents, and
   returns structured declaration error maps."
  ([staging host extra-fns vocab ordered]
   (eval-entries-into! staging host extra-fns vocab ordered {}))
  ([staging host extra-fns vocab ordered {:keys [tolerant? live-state skip-vocab-cache?]}]
   (let [db0 (:db @staging)
         vocab-fast? (and (not skip-vocab-cache?)
                          (not tolerant?)
                          (seq vocab)
                          (empty? (:propositions db0))
                          (empty? (:relations db0))
                          (not= "1" (System/getenv "KIMUN_NO_VOCAB_CACHE")))
         vocab-snap (when vocab-fast?
                      (load-or-build-vocab-snapshot!
                       host vocab
                       (fn []
                         (let [v-staging (atom {:db (db/empty-db) :handlers {} :hook-fns {} :declaration-errors [] :tolerant? false})]
                           (eval-entries-into! v-staging host {} vocab vocab {:tolerant? false :skip-vocab-cache? true})
                           (let [vdb (:db @v-staging)]
                             {:db (select-keys vdb [:contexts :relations :propositions :prop-index :types :type-bindings])
                              :ctx-exports (db->ctx-exports vdb)})))))
         _ (when vocab-snap
             (swap! staging update :db
                    (fn [cur]
                      (merge cur (:db vocab-snap)))))
         vocab-ctx-set (if vocab-snap
                         (into #{} (map #(get-in % [:info :context])) vocab)
                         #{})
         active-vocab (if vocab-snap [] vocab)
         active-ordered (if vocab-snap
                          (vec (remove #(contains? vocab-ctx-set (get-in % [:info :context])) ordered))
                          ordered)
         active-ctx (atom nil)
         active-at (atom nil)
         active-aliases (atom {})
         active-ns-meta (atom {})
         active-canon (atom #{})
         active-scope (atom nil)
         active-shape-aliases (atom nil)
         eval-active? (atom true)
         target-live (or live-state staging)
         state-fn (fn [] (if @eval-active? staging target-live))
         extra-m (or extra-fns {})
         extra-syms (set (keys extra-m))
         impl (session-impl-fns state-fn host active-ctx active-at active-aliases active-ns-meta active-canon active-scope active-shape-aliases true extra-syms true)
         q-fns (merge extra-m (query-fns state-fn) {'d-transact! (get impl 'd-transact!)})
         reserved-syms (into (into gate/vocabulary-symbols extra-syms) (keys q-fns))
         db-init (:db @staging)
         ctx-exports (atom (or (:ctx-exports vocab-snap)
                               (db->ctx-exports db-init)))
         ctx-prefixes (atom (into {}
                                  (keep (fn [{:keys [info]}]
                                          (when-let [p (:default-prefix info)]
                                            [(str (:context info)) p])))
                                  (concat vocab ordered)))
         failed-ctxs (atom #{})
         eval-errs (atom [])]
     (try
       ;; Phase 1 for vocab.* contexts: register contexts and relation signatures so
       ;; mutually requiring vocabularies (e.g. rdf <-> rdfs) resolve cleanly in Phase 2.
       (doseq [{:keys [file text info]} active-vocab
               :let [c-sym (:context info)]
               :when (not (contains? (db/contexts (:db @staging)) (str c-sym)))]
       (let [run-phase1 (fn []
                          (let [how (or (:how info) :declared)
                                by (:by info)
                                rel-forms (scan-vocab-rel-forms text)
                                rel-ops (for [{:keys [relation doc kind line] rel-by :by} rel-forms]
                                          {:op :def-relation
                                           :relation relation
                                           :doc doc
                                           :kind kind
                                           :context (str c-sym)
                                           :at {:file file :line line}
                                           :how how
                                           :by (or rel-by by)})
                                ops (cond-> (vec rel-ops)
                                      (some? (:iri info))
                                      (into [{:op :def-context :context (str c-sym) :iri (:iri info)
                                              :at {:file file :line 1} :how how :by by}]))
                                rel-set (into #{} (map :relation) rel-forms)]
                            (when (seq ops)
                              (swap! staging update :db db/transact host ops))
                            (swap! ctx-exports assoc c-sym {:helpers {}
                                                            :relations rel-set
                                                            :terms rel-set})))]
         (if tolerant?
           (try (run-phase1)
                (catch Throwable e
                  (swap! failed-ctxs conj c-sym)
                  (swap! eval-errs conj (gate/ex->decl-error file (unwrap-domain e)))))
           (run-phase1))))
     (doseq [{:keys [file text info]} active-ordered
             :let [c-sym (:context info)]]
       (let [blocked (when tolerant?
                       (first (filter #(contains? @failed-ctxs (:context %)) (:requires info))))]
         (if blocked
           (do
             (swap! failed-ctxs conj c-sym)
             (swap! eval-errs conj {:kind :declare/blocked-by-dependency
                                    :file file
                                    :line (or (:line blocked) (:line info) 0)
                                    :blocked-by (str (:context blocked))
                                    :message (str file ":" (or (:line blocked) (:line info) 0)
                                                  ": skipped because required context `" (:context blocked) "` failed")
                                    :data {:file file :context (str (:context blocked))}}))
           (let [stage-snap (when tolerant? @staging)
                 exports-snap (when tolerant? @ctx-exports)
                 aliases (into {} (keep (fn [{:keys [context as]}]
                                          (when as [(str as) (str context)])))
                               (:requires info))
                 ns-meta {:how (or (:how info) :declared) :by (:by info)}
                 canon-info (if (gate/vocab-context? c-sym)
                              {:active-canon #{} :uses-canon? false}
                              (gate/scan-canon-usage text))
                 file-canon (if (:uses-canon? canon-info) (:active-canon canon-info) #{})
                 extra-ns (into {}
                                (keep (fn [{req-c :context}]
                                        (when-let [ex (get @ctx-exports req-c)]
                                          [req-c (:helpers ex)])))
                                (:requires info))
                 rel-sets (into {}
                                (map (fn [{req-c :context}]
                                       [req-c (get-in @ctx-exports [req-c :relations] #{})]))
                                (:requires info))
                 term-sets (into {}
                                 (map (fn [{req-c :context}]
                                        [req-c (get-in @ctx-exports [req-c :terms]
                                                       (get-in @ctx-exports [req-c :relations] #{}))]))
                                 (:requires info))
                 referred-rels (into {}
                                     (for [{req-c :context rs :refer} (:requires info)
                                           :let [rels (get rel-sets req-c #{})]
                                           r rs
                                           :when (contains? rels (str r))]
                                       [(str r) (str req-c)]))
                 referred-helpers (into #{}
                                        (for [{req-c :context rs :refer} (:requires info)
                                              :let [rels (get rel-sets req-c #{})
                                                    hs (get extra-ns req-c {})]
                                              r rs
                                              :when (and (not (contains? rels (str r)))
                                                         (contains? hs r))]
                                          r))
                 vocab? (gate/vocab-context? c-sym)
                 local-scan (if vocab?
                              {:local-rels #{} :local-types #{} :local-defs #{}}
                              (resolve/scan-local-defs text))
                 pkg-prefixes (resolve/load-default-prefixes @ctx-prefixes)
                 scope (resolve/build-scope
                        {:context c-sym
                         :local (:local-rels local-scan)
                         :local-types (:local-types local-scan)
                         :refer referred-rels
                         :aliases aliases
                         :vocab (:vocab info)
                         :required (into {} (for [[rc ts] term-sets] [(str rc) ts]))
                         :relations (into {} (for [[rc rs] rel-sets] [(str rc) rs]))
                         :pkg-prefixes pkg-prefixes
                         :active-canon file-canon})
                 scoped (if vocab?
                          {:implicit-aliases {} :ambiguous-prefixes {} :auto-rels {} :ambiguous-rels {}}
                          (resolve/scoped-bindings scope (:local-defs local-scan)))
                 shape-aliases (merge (into {} (map (fn [[k v]] [(str k) (str v)])) (:implicit-aliases scoped)) aliases)
                 file-canon-rels (filterv (fn [r]
                                            (and (contains? gate/canonical-relations r)
                                                 (not (contains? (:auto-rels scoped) r))
                                                 (not (contains? (:ambiguous-rels scoped) r))
                                                 (not (contains? referred-rels r))))
                                          file-canon)
                 rel-by-ctx (:relations scope)
                 sci-ctx (sci/init {:classes {:allow []}
                                    :readers literal/tag-reader
                                    :deny gate/denied-symbols
                                    :namespaces (merge extra-ns
                                                       {c-sym q-fns
                                                        'kimun.session.impl impl})})
                 eval-ns (sci/create-ns c-sym nil)]
             (try
               (reset! active-ctx (str c-sym))
               (reset! active-at {:file file :line 1})
               (reset! active-aliases aliases)
               (reset! active-ns-meta ns-meta)
               (reset! active-canon file-canon)
               (reset! active-scope scope)
               (reset! active-shape-aliases shape-aliases)
               (when (and (not (gate/vocab-context? c-sym)) (some? (:iri info)))
                 (swap! staging update :db db/transact host
                        [{:op :def-context :context (str c-sym) :iri (:iri info)
                          :at {:file file :line 1} :how (:how ns-meta) :by (:by ns-meta)}]))
               (doseq [{req-c :context} (:requires info)
                       :let [rels (get rel-sets req-c)]]
                 (sci/create-ns req-c nil)
                 (when (or (seq rels) (= 'vocab.sh req-c))
                   (sci/eval-string+ sci-ctx (imported-rel-prelude req-c rels) {:ns (sci/create-ns req-c nil)})))
               (when (seq file-canon-rels)
                 (sci/eval-string+ sci-ctx (canon-rel-prelude file-canon-rels) {:ns eval-ns}))
               ;; `isa` is a kernel builtin, as in kimun.declare (owner, 2026-12-16): usable
               ;; undeclared unless the file defines, refers or auto-resolves its own
               (when (and (not vocab?)
                          (not (contains? (:local-rels local-scan) "isa"))
                          (not (contains? referred-rels "isa"))
                          (not (contains? (:auto-rels scoped) "isa"))
                          (not (contains? (:ambiguous-rels scoped) "isa")))
                 (sci/eval-string+ sci-ctx "(defmacro isa [& args] (kimun.session.impl/expand-rel 'kimun.session #{} 'isa &form &env args resolve))" {:ns eval-ns}))
               (doseq [[p-sym target-sym] (:implicit-aliases scoped)]
                 (sci/create-ns target-sym nil)
                 (sci/eval-string+ sci-ctx (str "(clojure.core/alias '" p-sym " '" target-sym ")") {:ns eval-ns}))
               (doseq [[p cands] (:ambiguous-prefixes scoped)
                       :when (not (contains? rel-by-ctx p))
                       :let [pre-rels (into #{} (mapcat #(get rel-by-ctx %)) cands)]
                       :when (seq pre-rels)]
                 (sci/eval-string+ sci-ctx
                                   (resolve/ambiguous-prefix-prelude 'kimun.session.impl/ambiguous-prefix p cands pre-rels)
                                   {:ns (sci/create-ns (symbol p) nil)}))
               (let [ap (resolve/auto-rel-prelude 'kimun.session.impl/expand-rel-as 'kimun.session.impl/ambiguous-name scoped)]
                 (when-not (str/blank? ap)
                   (sci/eval-string+ sci-ctx ap {:ns eval-ns})))
               (sci/eval-string+ sci-ctx (vocab-macros-src c-sym referred-helpers) {:ns eval-ns})
               (sci/eval-string+ sci-ctx (str text) {:ns eval-ns})
               (let [pubs (:val (sci/eval-string+ sci-ctx (str "(ns-publics '" c-sym ")") {:ns eval-ns}))
                     helpers (into {}
                                   (keep (fn [[sym v]]
                                           (when (and (not (contains? reserved-syms sym))
                                                      (instance? clojure.lang.IDeref v)
                                                      (not (:macro (meta v)))
                                                      (fn? @v))
                                             [sym @v])))
                                   pubs)
                     db-now (:db @staging)
                     own-rel-map (into {}
                                       (for [[_ rel] (db/relations db-now)
                                             :when (= (str c-sym) (:context rel))]
                                         [(:name rel) rel]))
                     own-rels (set (keys own-rel-map))
                     own-props (filter #(= (str c-sym) (:context %)) (:propositions db-now))
                     own-types (into {} (filter (fn [[_ t]] (= (str c-sym) (:context t))) (:types db-now)))
                     own-terms (resolve/defined-terms-of (str c-sym) {:relations own-rel-map :types own-types :propositions own-props})]
                 (swap! ctx-exports assoc c-sym {:helpers helpers :relations own-rels :terms own-terms}))
               (catch Throwable e
                 (if tolerant?
                   (do
                     (reset! staging stage-snap)
                     (reset! ctx-exports exports-snap)
                     (swap! failed-ctxs conj c-sym)
                     (swap! eval-errs conj (gate/ex->decl-error file (unwrap-domain e))))
                   (unwrap-error e)))
               (finally
                 (reset! active-ctx nil)
                 (reset! active-at nil)
                 (reset! active-aliases {})
                 (reset! active-ns-meta {})
                 (reset! active-canon #{})
                 (reset! active-scope nil)
                 (reset! active-shape-aliases nil)))))))
     @eval-errs
       (finally
         (reset! eval-active? false))))))

(defn load-sources!
  "Evaluates governed source declarations `[{:file :text}]` in dependency order
   (with on-demand classpath loading of `vocab.*` and `vocab.canon`
   requirements) into `session`, atomically committing new DB assertions, types,
   plugins, commands, and handlers. Pass `{:tolerant? true}` to isolate broken
   files and record structured `:declaration-errors` instead of aborting."
  ([session sources] (load-sources! session sources {}))
  ([{:keys [state live-state host extra-fns]} sources {:keys [tolerant?]}]
   (let [live (or live-state state)]
     (if tolerant?
       (let [{:keys [vocab ordered-user errors]} (gate/plan-tolerant-sources sources #(parse-ns-header %2 %1))
             ordered (concat vocab ordered-user)
             staging (atom (dissoc @state :engine))
             eval-errs (eval-entries-into! staging host extra-fns vocab ordered {:tolerant? true :live-state live})
             extra-errs (atom (into (vec errors) eval-errs))
             _ (try (hooks/check-policy! (:db @staging))
                    (catch Throwable e
                      (swap! extra-errs conj (gate/ex->decl-error nil (unwrap-domain e)))))
             _ (try (projection/validate-projections! (:db @staging))
                    (catch Throwable e
                      (swap! extra-errs conj (gate/ex->decl-error nil (unwrap-domain e)))))
             {:keys [db engine]} (swap! state (fn [s]
                                                (-> s
                                                    (assoc :db (:db @staging)
                                                           :handlers (:handlers @staging)
                                                           :hook-fns (:hook-fns @staging))
                                                    (update :declaration-errors (fnil into []) @extra-errs))))]
         (sync-engine! engine db {:full-sync? true})
         {:files (mapv :file ordered-user)
          :declaration-errors (vec @extra-errs)
          :summary (db/summary (:db @state))})
       (let [entries (mapv (fn [{:keys [file text]}]
                             {:file file :text text :info (parse-ns-header file text)})
                           sources)
             {:keys [by-ctx vocab user]} (resolve-source-entries entries)
             ordered (concat vocab (topo-order by-ctx user))
             staging (atom (dissoc @state :engine))]
         (eval-entries-into! staging host extra-fns vocab ordered {:tolerant? false :live-state live})
         ;; One contribution policy or none: two :decide hooks would leave nobody
         ;; knowing who decided (action/ambiguous-policy, and nothing is committed).
         (hooks/check-policy! (:db @staging))
         (projection/validate-projections! (:db @staging))
         (let [{:keys [db engine]} (swap! state assoc :db (:db @staging) :handlers (:handlers @staging)
                                          :hook-fns (:hook-fns @staging))]
           (sync-engine! engine db {:full-sync? true}))
         {:files (mapv :file entries)
          :summary (db/summary (:db @state))})))) )

(defn ensure-vocab!
  "Loads compiled vocabulary `vocab.<prefix>` (including `vocab.canon`) and its
   transitive `vocab.*` dependencies on demand from classpath resources into
   live `session` if not yet present. Returns true when loaded, false if
   already loaded or unknown."
  [{:keys [state host extra-fns]} prefix]
  (let [c-sym (symbol (if (str/starts-with? (str prefix) "vocab.")
                        (str prefix)
                        (str "vocab." prefix)))]
    (if (contains? (db/contexts (:db @state)) (str c-sym))
      false
      (if-not (gate/load-vocab-source c-sym)
        false
        (let [already (into {} (for [[c-str _] (db/contexts (:db @state))
                                     :when (str/starts-with? c-str "vocab.")]
                                 [(symbol c-str) :loaded]))
              {:keys [vocab]} (resolve-vocab-closure {} [c-sym])
              missing (vec (remove #(contains? already (get-in % [:info :context])) vocab))
              staging (atom (dissoc @state :engine))]
          (when (seq missing)
            (eval-entries-into! staging host extra-fns missing missing)
            (let [{:keys [db engine]} (swap! state assoc :db (:db @staging))]
              (sync-engine! engine db {})))
          (boolean (seq missing)))))))

(defn hook-fn
  "The `:run` function of the hook named `hook-name` declared in `session`, or
   nil (the database keeps the hook without it, as it keeps commands without
   their handlers)."
  [session hook-name]
  (get-in @(:state session) [:hook-fns hook-name]))

(defn transact!
  "Applies kernel `ops` (`{:op :assert ...}` maps, e.g. the `:calculated`
   propositions of a hook) to the live db of `session`, syncing the attached
   `EngineStore`; returns the new db. Nothing is written to disk and a `reload!`
   drops them."
  [{:keys [state host]} ops]
  (let [prev-box (volatile! nil)
        {:keys [db engine]} (swap! state (fn [s]
                                          (vreset! prev-box (:db s))
                                          (update s :db #(db/transact % host ops))))]
    (sync-engine! engine db (delta-sync-opts @prev-box db ops))
    db))

(defn apply-incremental!
  "Replaces the live `db` in `session` with `db-after` from an incremental
   source-file update, applying `delta` (`{:retract-sources :delta-db :activity
   :watermark :seq-offset}`) to any attached `EngineStore` without reloading
   declarations."
  [{:keys [state]} db-after delta]
  (let [{:keys [engine]} (swap! state assoc :db db-after)]
    (when engine
      (engine/apply-delta! engine (assoc (or delta {}) :db-after db-after)))
    db-after))

(defn dispatch!
  "Invokes a registered dynamic command handler for `plugin-or-group` and `sub`,
   supporting both `(fn [args opts ctx])` and `(fn [ctx])` handlers."
  [session plugin-or-group sub args opts ctx]
  (let [p-str (name-str plugin-or-group "plugin")
        cmd-key (if (some? sub)
                  (str p-str "/" (name-str sub "command"))
                  p-str)
        {:keys [db handlers]} @(:state session)
        handler (get handlers cmd-key)]
    (when-not handler
      (err/raise :session/unknown-command
                 (str "no handler registered for command `" cmd-key "`")
                 {:command cmd-key :plugin p-str :sub sub}))
    (let [args-v (vec (or args []))
          opts-m (or opts {})
          ctx-m (or ctx {})]
      (try
        (handler args-v opts-m ctx-m)
        (catch clojure.lang.ArityException e
          (if (str/includes? (or (ex-message e) "") "Wrong number of args (3)")
            (handler (merge {:args args-v :opts opts-m :db db} ctx-m))
            (throw e)))))))
