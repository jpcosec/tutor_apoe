(ns kimun.session.repl
  "Pure Ring 0 S-expression REPL interpreter over `kimun.kernel.graph.db`: evaluates
   symbolic expressions to query or transact relations, propositions, types,
   type bindings, plugins, and commands without touching disk or global state."
  (:require [clojure.string :as str]
            [kimun.base.interface.canon :as canon]
            [kimun.query.interface.datalog :as datalog]
            [kimun.graph.interface.db :as db]
            [kimun.base.interface.err :as err]
            [kimun.graph.interface.types :as types]))

(def help-entries
  "Catalog of supported S-expression forms in the Ring 0 kernel REPL."
  [{:form "(def-relation r doc)" :doc "Define a relation with a non-empty docstring."}
   {:form "(assert-prop r a b)" :doc "Assert a proposition (symbols become terms)."}
   {:form "(def-type name spec)" :doc "Register a universal type specification."}
   {:form "(type-of target type-name)" :doc "Bind a node/term to a type and assert an isa proposition."}
   {:form "(def-plugin name spec)" :doc "Register a governed plugin descriptor."}
   {:form "(def-command plugin name spec)" :doc "Register a command descriptor under a plugin."}
   {:form "(def-view name doc spec)" :doc "Declare a view: a spec with exactly one of :focus, :query or :hierarchy."}
   {:form "(q pattern & inputs)" :doc "Query propositions by {:r :a :b :context :exact} or Datomic [:find ... :where ...]."}
   {:form "(d-q query & inputs)" :doc "Evaluate a Datomic Datalog query against the kernel DB."}
   {:form "(d-pull pattern eid)" :doc "Pull attributes of an entity ID or [:entity/id ...] lookup ref."}
   {:form "(d-schema)" :doc "Return Kimun's canonical Datomic/Datalevin schema map."}
   {:form "(about target [opts])" :doc "Inspect a term or {:proposition id}."}
   {:form "(about-path path)" :doc "Inspect anchors, files patterns, generated paths, and sources for path."}
   {:form "(terms)" :doc "List all terms and implicit dotted ancestors."}
   {:form "(typed [opts])" :doc "List bound typed nodes, filtered by :type or :kind."}
   {:form "(types)" :doc "List registered universal type definitions."}
   {:form "(plugins)" :doc "List registered plugin descriptors."}
   {:form "(commands [plugin])" :doc "List registered command descriptors."}
   {:form "(relations)" :doc "List registered relations."}
   {:form "(views)" :doc "List declared views sorted by name."}
   {:form "(summary)" :doc "Return DB counts summary."}
   {:form "(do f1 f2 ...)" :doc "Evaluate forms sequentially, threading DB state."}
   {:form "(help)" :doc "List available REPL forms."}])

(defn- regex-escape
  "Escapes regex metacharacter `c`."
  [c]
  (if (contains? #{\\ \. \[ \] \{ \} \( \) \* \+ \? \^ \$ \|} c)
    (str "\\" c)
    (str c)))

(defn- default-match-glob?
  "Fallback Ring 0 glob matcher supporting `*`, `**`, and `?` over normalized paths."
  [pattern path]
  (let [cs (vec (str pattern))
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
    (boolean (re-matches rx (str path)))))

(defn- check-arity!
  "Raises `:repl/arity` when `args` does not satisfy `expected` count(s)."
  [op args expected]
  (let [cnt (count args)
        valid? (if (set? expected)
                 (contains? expected cnt)
                 (= cnt expected))]
    (when-not valid?
      (err/raise :repl/arity
                 (str "`" op "` expected " expected " argument(s), got " cnt)
                 {:op (str op) :expected expected :got cnt}))))

(defn- unwrap-quote
  "Unwraps `(quote x)` into `x`."
  [x]
  (if (and (seq? x) (= 'quote (first x)) (= 2 (count x)))
    (second x)
    x))

(defn- resolve-relation
  "Resolves relation symbol/string `r` against `db` and `context`."
  [db context r]
  (let [r' (unwrap-quote r)
        r-str (cond
                (string? r') r'
                (symbol? r') (str r')
                (keyword? r') (if-let [ns-part (namespace r')]
                                (str ns-part "/" (name r'))
                                (name r'))
                :else (err/raise :repl/invalid-form
                                 (str "relation must be a name, got " (pr-str r))
                                 {:relation r}))]
    (if (and context
             (not (str/includes? r-str "/"))
             (contains? (db/relations db) (str context "/" r-str)))
      (str context "/" r-str)
      r-str)))

(declare eval-form)

(defn- eval-node
  "Evaluates a node argument inside `assert-prop` or `type-of`, threading `db`."
  [host db arg opts]
  (let [arg (unwrap-quote arg)]
    (cond
      (symbol? arg)
      {:db db :value {:term (str arg)}}

      (and (seq? arg) (contains? #{"at" "files" "generated"} (some-> (first arg) name)))
      (let [head (name (first arg))
            args (rest arg)]
        (case head
          "at"
          (do (when (empty? args)
                (err/raise :repl/arity "`at` needs at least a path" {:op "at"}))
              (let [path (first args)
                    loc (vec (rest args))]
                (when-not (string? path)
                  (err/raise :repl/invalid-form "`at` path must be a string" {:path path}))
                {:db db :value {:anchor {:path path :locator loc}}}))

          "files"
          (do (check-arity! 'files args 1)
              (when-not (and (string? (first args)) (not (str/blank? (first args))))
                (err/raise :repl/invalid-form "`files` pattern must be a non-empty string" {:pattern (first args)}))
              {:db db :value {:files (first args)}})

          "generated"
          (do (check-arity! 'generated args #{1 2})
              (when-not (string? (first args))
                (err/raise :repl/invalid-form "`generated` path must be a string" {:path (first args)}))
              {:db db :value {:generated {:path (first args)}}})))

      (seq? arg)
      (let [{db' :db v :value} (eval-form host db arg opts)]
        (if (and (map? v) (string? (:id v)) (contains? v :r))
          {:db db' :value {:proposition (:id v)}}
          {:db db' :value v}))

      :else
      {:db db :value arg})))

(defn- prop-by-fields
  "Looks up the proposition for `[r-str a b context]` in `db` via canonical `:id`."
  [host db r-str a b context]
  (let [ctx-str (when (some? context) (str context))
        id (canon/digest host {:r r-str :a a :b b :context ctx-str})]
    (when-let [idx (get-in db [:prop-index id])]
      (nth (:propositions db) idx))))

(defn- eval-def-relation
  "Handles `(def-relation r doc)`."
  [host db args {:keys [context at]}]
  (check-arity! 'def-relation args 2)
  (let [[r doc] args
        r' (unwrap-quote r)
        db' (db/transact db host [{:op :def-relation
                                   :relation r'
                                   :doc doc
                                   :context context
                                   :at at}])
        r-str (if (keyword? r') (name r') (str r'))
        qname (if (and context (not (str/includes? r-str "/")))
                (str context "/" r-str)
                r-str)]
    {:db db' :value (get-in db' [:relations qname])}))

(defn- eval-assert-prop
  "Handles `(assert-prop r a b)`."
  [host db args {:keys [context at] :as opts}]
  (check-arity! 'assert-prop args 3)
  (let [[r a b] args
        r-str (resolve-relation db context r)
        {db1 :db a' :value} (eval-node host db a opts)
        {db2 :db b' :value} (eval-node host db1 b opts)
        db3 (db/transact db2 host [{:op :assert
                                    :r r-str
                                    :a a'
                                    :b b'
                                    :context context
                                    :at at}])
        prop (if (> (count (:propositions db3)) (count (:propositions db2)))
               (peek (:propositions db3))
               (prop-by-fields host db3 r-str a' b' context))]
    {:db db3 :value prop}))

(defn- type-key
  "Normalizes type/plugin/command name `x` to string."
  [x]
  (let [x' (unwrap-quote x)]
    (cond
      (string? x') x'
      (symbol? x') (str x')
      (keyword? x') (if-let [n (namespace x')] (str n "/" (name x')) (name x'))
      :else (err/raise :repl/invalid-form (str "expected name, got " (pr-str x)) {:value x}))))

(defn- eval-def-type
  "Handles `(def-type name spec)`."
  [host db args {:keys [context at]}]
  (check-arity! 'def-type args 2)
  (let [[nm spec] args
        k (type-key nm)
        db' (db/transact db host [{:op :def-type :name k :spec spec :context context :at at}])]
    {:db db' :value (get-in db' [:types k])}))

(defn- eval-type-of
  "Handles `(type-of target type-name)`."
  [host db args {:keys [context at] :as opts}]
  (check-arity! 'type-of args 2)
  (let [[target type-name] args
        {db1 :db t-node :value} (eval-node host db target opts)
        type-str (type-key type-name)
        db2 (db/transact db1 host [{:op :bind-type
                                    :target t-node
                                    :type type-str
                                    :context context
                                    :at at}])
        prop (if (> (count (:propositions db2)) (count (:propositions db1)))
               (peek (:propositions db2))
               (prop-by-fields host db2 "isa" t-node {:term type-str} context))]
    {:db db2
     :value {:target (:a prop)
             :type type-str
             :kind (types/node-kind (:a prop))
             :proposition prop}}))

(defn- eval-def-plugin
  "Handles `(def-plugin name spec)`."
  [host db args {:keys [context at]}]
  (check-arity! 'def-plugin args 2)
  (let [[nm spec] args
        k (type-key nm)
        db' (db/transact db host [{:op :def-plugin :name k :spec spec :context context :at at}])]
    {:db db' :value (get-in db' [:plugins k])}))

(defn- eval-def-command
  "Handles `(def-command plugin name spec)` or `(def-command plugin/name spec)`."
  [host db args {:keys [context at]}]
  (check-arity! 'def-command args #{2 3})
  (let [[p-str c-str spec]
        (if (= 2 (count args))
          (let [[target sp] args
                t-str (type-key target)]
            (if-let [idx (str/index-of t-str "/")]
              [(subs t-str 0 idx) (subs t-str (inc idx)) sp]
              [(or context "default") t-str sp]))
          (let [[plugin nm sp] args]
            [(type-key plugin) (type-key nm) sp]))
        db' (db/transact db host [{:op :def-command :plugin p-str :name c-str :spec spec :context context :at at}])]
    {:db db' :value (get-in db' [:commands (str p-str "/" c-str)])}))

(defn- eval-def-view
  "Handles `(def-view name doc spec)`."
  [host db args {:keys [context at]}]
  (check-arity! 'def-view args 3)
  (let [[nm doc spec] args
        k (type-key nm)
        db' (db/transact db host [{:op :def-view :name k :doc doc :spec (unwrap-quote spec)
                                   :context context :at at}])]
    {:db db' :value (get-in db' [:views k])}))

(defn- eval-about
  "Handles `(about target)` or `(about target opts)`."
  [db args]
  (check-arity! 'about args #{1 2})
  (let [[target opts] args
        target' (unwrap-quote target)
        norm-target (if (symbol? target') (str target') target')]
    {:db db :value (db/about db norm-target (or opts {}))}))

(defn eval-form
  "Evaluates a single symbolic S-expression `form` purely against `host` and
   `db`, returning `{:db db' :value v}`. Options: `:context`, `:at`, and
   `:match-glob` `(fn [pattern path] bool)`."
  ([host db form] (eval-form host db form {}))
  ([host db form {:keys [match-glob] :as opts}]
   (if-not (seq? form)
     {:db db :value form}
     (let [head (first form)
           args (rest form)]
       (when-not (symbol? head)
         (err/raise :repl/invalid-form
                    (str "REPL form head must be a symbol, got " (pr-str head))
                    {:form form}))
       (case (name head)
         "def-relation" (eval-def-relation host db args opts)
         "relation"     (eval-def-relation host db args opts)
         "assert-prop"  (eval-assert-prop host db args opts)
         "def-type"     (eval-def-type host db args opts)
         "type-of"      (eval-type-of host db args opts)
         "def-plugin"   (eval-def-plugin host db args opts)
         "def-command"  (eval-def-command host db args opts)
         "def-view"     (eval-def-view host db args opts)
         "q"            (let [pat (unwrap-quote (first args))
                             inputs (mapv unwrap-quote (rest args))]
                         (when (and (not (empty? args)) (not (or (map? pat) (nil? pat) (vector? pat))))
                           (err/raise :repl/invalid-form (str "`q` pattern must be map, nil, or Datalog vector, got " (pr-str pat)) {:pattern pat}))
                         {:db db :value (if (and (vector? pat) (some #{:find} pat))
                                         (apply datalog/datalog-q db pat inputs)
                                         (apply db/q db pat inputs))})
         "d-q"          (do (when (empty? args)
                              (err/raise :repl/arity "`d-q` requires at least a query argument" {:op "d-q"}))
                            (let [query (unwrap-quote (first args))
                                  inputs (mapv unwrap-quote (rest args))]
                              {:db db :value (apply datalog/datalog-q db query inputs)}))
         "d-pull"       (do (check-arity! 'd-pull args 2)
                            {:db db :value (datalog/db-pull db (unwrap-quote (first args)) (unwrap-quote (second args)))})
         "d-schema"     (do (check-arity! 'd-schema args 0)
                            {:db db :value datalog/kimun-schema})
         "about"        (eval-about db args)
         "about-path"   (do (check-arity! 'about-path args 1)
                            {:db db :value (db/about-path db (first args) (or match-glob default-match-glob?))})
         "terms"        (do (check-arity! 'terms args 0)
                            {:db db :value (db/terms db)})
         "typed"        (do (check-arity! 'typed args #{0 1})
                            {:db db :value (db/typed-nodes db (or (unwrap-quote (first args)) {}))})
         "types"        (do (check-arity! 'types args 0)
                            {:db db :value (db/types db)})
         "plugins"      (do (check-arity! 'plugins args 0)
                            {:db db :value (db/plugins db)})
         "commands"     (do (check-arity! 'commands args #{0 1})
                            {:db db :value (if (seq args)
                                             (db/commands db (unwrap-quote (first args)))
                                             (db/commands db))})
         "relations"    (do (check-arity! 'relations args 0)
                            {:db db :value (db/relations db)})
         "views"        (do (check-arity! 'views args 0)
                            {:db db :value (db/views db)})
         "summary"      (do (check-arity! 'summary args 0)
                            {:db db :value (db/summary db)})
         "help"         (do (check-arity! 'help args 0)
                            {:db db :value help-entries})
         "do"           (reduce (fn [{cur-db :db} f] (eval-form host cur-db f opts))
                                {:db db :value nil}
                                args)
         (err/raise :repl/unknown-form
                    (str "unknown kernel REPL form: `" head "`")
                    {:form form :op (name head)}))))))

(defn eval-forms
  "Evaluates a sequence of S-expression `forms` in order, threading `:db` and
   returning `{:db db' :value last-value}`."
  ([host db forms] (eval-forms host db forms {}))
  ([host db forms opts]
   (reduce (fn [{cur-db :db} form] (eval-form host cur-db form opts))
           {:db db :value nil}
           forms)))
