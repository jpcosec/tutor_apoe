(ns kimun.graph.db
  "Pure immutable Ring 0 knowledge database: stores relations, content-addressed
   propositions (with deduplication into `:also-at`), universal type definitions
   and bindings, plugin descriptors, and command descriptors.

   Who said it and how it is known (docs/v2/principios.md, principle 6): every
   proposition carries `:how`, one of `hows`, and `:by`, a string or nil.
   `:declared` is written in a declaration (`:by` from the metadata of the form,
   nil when it has none: «sin autor»); `:observed` was emitted by the reader of a
   `(reading ...)` (`:by` is `\"reading <file>:<line>\"`) or by an `:observe` hook;
   `:proposed` is what a party suggests and nobody has accepted yet (a `:propose`
   hook, `kimun.kernel.action.hooks`); `:calculated` is derived by kimun (e.g. the
   dotted hierarchy of a name).
   An op without `:how` is `:declared`. The same proposition written again keeps
   its first `:how`/`:by` and adds `(assoc at :how how :by by)` to `:also-at`.
   Relations, types, type bindings, views, projections, plugins, commands and hooks carry
   `:how` and `:by` next to their `:at` too."
  (:require [clojure.string :as str]
            [kimun.base.interface.canon :as canon]
            [kimun.base.interface.err :as err]
            [kimun.graph.hierarchy :as hierarchy]
            [kimun.graph.literal :as literal]
            [kimun.graph.types :as types]))

(defn empty-db
  "Returns an empty immutable kernel database value."
  []
  {:relations     {}
   :propositions  []
   :prop-index    {}
   :types         {}
   :type-bindings {}
   :views         {}
   :projections   {}
   :plugins       {}
   :commands      {}})

(defn- name-str
  "Extracts a non-blank string name from string, symbol, or keyword `x`; raises
   `:db/invalid-name` otherwise."
  [x label]
  (let [s (cond
            (string? x)  x
            (symbol? x)  (str x)
            (keyword? x) (if-let [ns-part (namespace x)]
                           (str ns-part "/" (name x))
                           (name x))
            :else        nil)]
    (when-not (and (string? s) (not (str/blank? s)))
      (err/raise :db/invalid-name
                 (str label " must be a non-blank name, got " (pr-str x))
                 {:label label :value x}))
    s))

(defn- opt-context
  "Normalizes an optional context to a string or nil."
  [ctx]
  (when (some? ctx)
    (let [s (name-str ctx "context")]
      s)))

(def hows
  "The ways a proposition is known (principle 6): `:declared`, `:observed`,
   `:proposed` (what a `:propose` hook suggests) and `:calculated`."
  #{:declared :observed :proposed :calculated})

(defn- provenance
  "`{:how k :by s-or-nil}` of op `op`: `:how` defaults to `:declared`; raises
   `:db/invalid-op` when `:how` is not one of `hows` or `:by` is neither a
   string nor nil."
  [{:keys [how by] :as op}]
  (let [how (or how :declared)]
    (when-not (contains? hows how)
      (err/raise :db/invalid-op (str ":how must be one of " (pr-str (sort hows)) ", got " (pr-str how)) {:op op}))
    (when-not (or (nil? by) (string? by))
      (err/raise :db/invalid-op (str ":by must be a string or nil, got " (pr-str by)) {:op op}))
    {:how how :by by}))

(defn- normalize-node
  "Normalizes and validates a proposition node under `host`; symbols become
   `{:term (str sym)}`. A typed literal or text with a language must have a valid
   form (`kimun.kernel.graph.literal/check`), else `:graph/bad-literal`. An IRI
   term `{:term s :iri true}` is validated via `literal/check-iri`. Vectors are
   normalized recursively as `:collection` nodes."
  [host node]
  (let [tagged (cond
                 (symbol? node) {:term (str node)}
                 (vector? node) (mapv #(normalize-node host %) node)
                 :else node)
        kind (types/node-kind tagged)]
    (when (= :unknown kind)
      (err/raise :db/invalid-node
                 (str "invalid node in proposition: " (pr-str node))
                 {:node node}))
    (when (and (map? tagged) (:iri tagged))
      (literal/check-iri (:term tagged)))
    (when (literal/typed? tagged) (literal/check tagged))
    (err/rescue
     (fn [e]
       (err/raise :db/invalid-node
                  (str "node is not canonical: " (ex-message e))
                  {:node node :cause (ex-data e)}))
     (let [norm (canon/normalize host tagged)]
       (canon/canon-str host norm)
       norm))))

(defn- apply-def-relation
  "Registers a relation in `db` with optional `:kind` (`:object`, `:datatype`,
   `:annotation`, or `:property`, defaulting to `:property`)."
  [db {:keys [relation doc context at kind] :as op}]
  (let [r-str (name-str relation "relation")
        prov (provenance op)
        ctx-str (opt-context context)
        rel-kind (if (nil? kind) :property kind)
        _ (when-not (contains? types/relation-kinds rel-kind)
            (err/raise :db/invalid-relation
                       (str "relation `" r-str "` :kind must be one of "
                            (pr-str (sort types/relation-kinds)) ", got " (pr-str kind))
                       {:relation r-str :kind kind}))
        _ (when-not (and (string? doc) (not (str/blank? doc)))
            (err/raise :db/invalid-relation
                       (str "relation `" r-str "` requires a non-empty docstring")
                       {:relation r-str}))
        qname (if (and ctx-str (not (str/includes? r-str "/")))
                (str ctx-str "/" r-str)
                r-str)
        local-name (last (str/split r-str #"/" -1))
        existing (get-in db [:relations qname])]
    (when (and existing (or (not= (:doc existing) doc)
                            (not= (or (:kind existing) :property) rel-kind)))
      (err/raise :db/relation-redefined
                 (str "relation `" qname "` is already defined with another docstring or kind")
                 {:relation qname :existing (:doc existing) :doc doc :kind rel-kind :at at}))
    (if existing
      db
      (assoc-in db [:relations qname]
                (merge {:relation qname
                        :name local-name
                        :context ctx-str
                        :doc doc
                        :kind rel-kind
                        :at at}
                       prov)))))

(defn proposition-id
  "The canonical `:id` `db` gives the proposition `{:r :a :b :context}` under
   `host` (its nodes normalized as `transact` normalizes them); raises as
   `transact` would on a bad relation name or node."
  [host {:keys [r a b context]}]
  (canon/digest host {:r (name-str r "relation")
                      :a (normalize-node host a)
                      :b (normalize-node host b)
                      :context (opt-context context)}))

(def proposition-notes
  "Keys an `:assert` op may carry onto its proposition, outside its `:id`: `:why`
   (the reason of a `:proposed` one), `:fingerprint` (the hash of the anchored
   part an `:observed` one was read from), `:reason` and `:replaces` (the id
   of the proposition it revises, principle 7), and `:source`/`:sources` (the
   originating source file(s) of an `:observed` proposition for incremental updates)."
  [:why :fingerprint :reason :replaces :source :sources])

(def ^:private builtin-relations
  "Kernel built-in relations implicitly available without `:def-relation`."
  #{"isa" "action/accepted" "action/dismissed" "vocab.rdfs/subClassOf" "vocab.rdf/type"})

(defn- lookup-relation
  "Resolves relation `r-str` (under optional `ctx-str`) in `db`; kernel built-in
   relations (`\"isa\"`, `\"action/accepted\"`, `\"action/dismissed\"`) are `:property`."
  [db r-str ctx-str]
  (if (contains? builtin-relations r-str)
    {:relation r-str :kind :property}
    (or (get-in db [:relations r-str])
        (when (and ctx-str (not (str/includes? r-str "/")))
          (get-in db [:relations (str ctx-str "/" r-str)])))))

(defn- check-assert-rab!
  "Enforces R/A/B on `r-str` and object `b'`: `r-str` must be a declared
   relation (or kernel built-in), `:object` forbids literals as B, and
   `:datatype`/`:annotation` require a literal as B."
  [db r-str ctx-str b' at]
  (let [rel (lookup-relation db r-str ctx-str)]
    (when-not rel
      (err/raise :graph/undeclared-relation
                 (str "undeclared relation `" r-str "`")
                 {:relation r-str :context ctx-str :at at}))
    (let [k (or (:kind rel) :property)
          b-kind (types/node-kind b')]
      (case k
        :object
        (when (= :literal b-kind)
          (err/raise :graph/bad-object-kind
                     (str "relation `" r-str "` is :object and requires a non-literal object, got " (pr-str b'))
                     {:relation r-str :kind k :object b' :object-kind b-kind :at at}))
        (:datatype :annotation)
        (when (not= :literal b-kind)
          (err/raise :graph/bad-object-kind
                     (str "relation `" r-str "` is " k " and requires a literal object, got " (pr-str b'))
                     {:relation r-str :kind k :object b' :object-kind b-kind :at at}))
        :property nil))))

(defn- max-prop-rev
  "Highest revision index assigned across `(:propositions db)` and their
   `:also-at` history entries (`-1` when empty)."
  [db]
  (reduce-kv (fn [mx idx p]
               (let [m1 (max mx (long idx) (long (or (:rev p) -1)))]
                 (reduce (fn [m entry] (max m (long (or (:rev entry) -1))))
                         m1
                         (:also-at p))))
             -1
             (vec (:propositions db))))

(defn- apply-assert
  "Asserts a proposition into `db`, deduplicating by canonical `:id`: a repeated
   one keeps its first `:at`, `:how` and `:by`, and appends the new position (and
   any `:replaces` / `:reason` with monotonic `:rev`) to `:also-at`. Enforces
   R/A/B against declared relations and their `:kind`."
  [db host {:keys [r a b context at] :as op}]
  (let [r-str (name-str r "relation")
        {:keys [how by] :as prov} (provenance op)
        ctx-str (opt-context context)
        a' (normalize-node host a)
        b' (normalize-node host b)
        _ (check-assert-rab! db r-str ctx-str b' at)
        id (canon/digest host {:r r-str :a a' :b b' :context ctx-str})]
    (if-let [idx (get-in db [:prop-index id])]
      (if (or (some? at) (some? (:replaces op)) (some? (:reason op)))
        (let [entry (cond-> (merge (or at {}) {:how how :by by})
                      (:replaces op) (assoc :replaces (:replaces op) :rev (inc (max-prop-rev db)))
                      (:reason op) (assoc :reason (:reason op)))]
          (update-in db [:propositions idx :also-at] (fnil conj []) entry))
        db)
      (let [idx (count (:propositions db))
            max-rev (when (:replaces op) (max-prop-rev db))
            prop (cond-> (merge {:r r-str :a a' :b b' :context ctx-str :at at :id id :how how :by by}
                                (into {} (filter (comp some? val)) (select-keys op proposition-notes)))
                   (and (:replaces op) (>= max-rev idx))
                   (assoc :rev (inc max-rev)))]
        (-> db
            (update :propositions conj prop)
            (assoc-in [:prop-index id] idx))))))

(defn- apply-def-type
  "Registers a universal type definition in `db`."
  [db {:keys [name spec context at] :as op}]
  (let [type-name (name-str name "type name")
        prov (provenance op)
        ctx-str (opt-context context)
        check (types/valid-type-def? spec)]
    (when-not (:ok? check)
      (err/raise :db/invalid-type-def
                 (str "invalid type `" type-name "`: " (:error check))
                 {:name type-name :spec spec :error (:error check) :at at}))
    (assoc-in db [:types type-name]
              (merge {:name type-name
                      :spec spec
                      :context ctx-str
                      :at at}
                     prov))))

(defn- apply-bind-type
  "Binds `target` to `type` in `:type-bindings` and asserts an `\"isa\"` proposition."
  [db host {:keys [target type context at] :as op}]
  (let [target' (normalize-node host target)
        {:keys [how by] :as prov} (provenance op)
        type-str (name-str type "type name")
        ctx-str (opt-context context)
        binding-entry (merge {:target target'
                              :type type-str
                              :kind (types/node-kind target')
                              :context ctx-str
                              :at at}
                             prov)
        db' (assoc-in db [:type-bindings [target' type-str]] binding-entry)]
    (apply-assert db' host {:r "isa"
                            :a target'
                            :b {:term type-str}
                            :context ctx-str
                            :at at
                            :how how
                            :by by})))

(defn- apply-def-plugin
  "Registers a governed plugin descriptor in `db`."
  [db {:keys [name spec context at] :as op}]
  (let [plugin-name (name-str name "plugin name")
        prov (provenance op)
        ctx-str (opt-context context)
        check (types/valid-plugin-def? spec)]
    (when-not (:ok? check)
      (err/raise :db/invalid-plugin-def
                 (str "invalid plugin `" plugin-name "`: " (:error check))
                 {:name plugin-name :spec spec :error (:error check) :at at}))
    (assoc-in db [:plugins plugin-name]
              (merge {:name plugin-name
                      :spec (dissoc spec :handler)
                      :context ctx-str
                      :at at}
                     prov))))

(defn- apply-def-command
  "Registers a governed command descriptor under `plugin` in `db`."
  [db {:keys [plugin name spec context at] :as op}]
  (let [plugin-str (name-str plugin "plugin name")
        prov (provenance op)
        cmd-str (name-str name "command name")
        ctx-str (opt-context context)
        check (types/valid-command-def? spec)
        cmd-key (str plugin-str "/" cmd-str)]
    (when-not (:ok? check)
      (err/raise :db/invalid-command-def
                 (str "invalid command `" cmd-key "`: " (:error check))
                 {:plugin plugin-str :name cmd-str :spec spec :error (:error check) :at at}))
    (assoc-in db [:commands cmd-key]
              (merge {:plugin plugin-str
                      :name cmd-str
                      :spec (dissoc spec :handler)
                      :context ctx-str
                      :at at}
                     prov))))

(def view-selectors
  "The keys of a view spec that choose its nodes; a spec has exactly one
   (docs/v2/drafts/diseno-vistas-y-grafo.md §3.3)."
  [:focus :query :hierarchy])

(defn- view-invalid
  "Raises `:view/invalid` with message `msg` for `spec`."
  [msg spec]
  (err/raise :view/invalid (str "invalid view spec: " msg) {:spec spec}))

(defn check-view-spec
  "Returns the view `spec` when it is valid, else raises `:view/invalid`. A
   spec is a map with exactly one of `:focus` (a non-blank reference string),
   `:query` (a Datalog vector or map, or its EDN text) or `:hierarchy` (a
   non-blank prefix string); optional `:depth` (non-negative integer),
   `:direction` (`:out`, `:in`, `:both` or their names), `:relations` and
   `:types` (sequences of non-blank strings), `:limit` (positive integer) and
   `:edges` (`\"tree\"` or `\"all\"`)."
  [spec]
  (when-not (map? spec)
    (view-invalid (str "a view spec is a map, got " (pr-str spec)) spec))
  (let [chosen (filterv #(contains? spec %) view-selectors)
        blank? (fn [x] (not (and (string? x) (not (str/blank? x)))))
        strs? (fn [x] (and (sequential? x) (every? (complement blank?) x)))]
    (when-not (= 1 (count chosen))
      (view-invalid (str "it needs exactly one of :focus, :query or :hierarchy, got "
                         (if (seq chosen) (pr-str chosen) "none"))
                    spec))
    (when (and (contains? spec :focus) (blank? (:focus spec)))
      (view-invalid ":focus must be a non-blank reference string" spec))
    (when (and (contains? spec :hierarchy) (blank? (:hierarchy spec)))
      (view-invalid ":hierarchy must be a non-blank prefix string" spec))
    (when (and (contains? spec :query)
               (not (or (vector? (:query spec)) (map? (:query spec))
                        (not (blank? (:query spec))))))
      (view-invalid ":query must be a Datalog vector or map, or its EDN text" spec))
    (when (and (contains? spec :depth) (not (nat-int? (:depth spec))))
      (view-invalid ":depth must be a non-negative integer" spec))
    (when (and (contains? spec :direction)
               (not (contains? #{:out :in :both "out" "in" "both"} (:direction spec))))
      (view-invalid ":direction must be :out, :in or :both" spec))
    (doseq [k [:relations :types]
            :when (and (contains? spec k) (not (strs? (get spec k))))]
      (view-invalid (str k " must be a list of non-blank strings") spec))
    (when (and (contains? spec :limit) (not (pos-int? (:limit spec))))
      (view-invalid ":limit must be a positive integer" spec))
    (when (and (contains? spec :edges) (not (contains? #{"tree" "all"} (:edges spec))))
      (view-invalid ":edges must be \"tree\" or \"all\"" spec))
    spec))

(defn- apply-def-view
  "Registers a declared view `{:name :doc :spec :context :at :how :by}` under
   `:views`; raises `:view/invalid` on a blank docstring or an invalid spec."
  [db {:keys [name doc spec context at] :as op}]
  (let [view-name (name-str name "view name")
        prov (provenance op)]
    (when-not (and (string? doc) (not (str/blank? doc)))
      (err/raise :view/invalid (str "view `" view-name "` requires a non-empty docstring")
                 {:name view-name :at at}))
    (check-view-spec spec)
    (assoc-in db [:views view-name]
              (merge {:name view-name :doc doc :spec spec :context (opt-context context) :at at}
                     prov))))

(def hook-triggers
  "What can fire a hook in this cut (docs/v2/principios.md, Acción): `:manual`
   (someone asked, `run-hook`), `:before-write` (someone asked to write) and
   `:anchor-changed` (Sostén found a node `:moved` or `:loose`, `react`) and
   `:contribution` (a model contributed a proposition, `contribute!`: the
   policy decides what happens to it) and `:after-activity` (K1: the funnel
   recorded a write's provenance activity, subject = its id)."
  #{:manual :before-write :anchor-changed :contribution :after-activity})

(def hook-effects
  "What a hook may do, lowest consequence first: `:calculate`, `:observe`
   (observe something and anchor the result with its fingerprint), `:propose`
   (leave propositions a person declares or dismisses) and `:reject` (a write
   that was asked for); `:decide` is the policy over a model's contribution
   (accept it, leave it as a proposal or discard it)."
  #{:calculate :observe :propose :reject :decide})

(def hook-scopes
  "What a hook may touch: `:calculate` (only calculate) or `:write-inside`."
  #{:calculate :write-inside})

(defn check-hook-spec
  "Returns normalized hook `spec` when it is valid, else raises
   `:action/invalid-hook`. A spec is a map with `:on`, a non-empty set of
   `hook-triggers`; `:effect`, one of `hook-effects`; `:scope`, one of
   `hook-scopes`; `:run`, a function of one argument (kept out of the
   database); optional `:when`, a Datalog query as a vector or a map; and
   optional `:class` OR `:projection` (only valid on `:decide` hooks, scoping
   that policy to subjects of a class or `def-projection`). No other key is
   accepted. An `:observe` or `:propose` hook must have `:scope :calculate` (in
   this cut neither writes anywhere), else `:action/out-of-scope`. A `:decide`
   hook (a contribution policy) must have `:scope :calculate` too and `:on
   #{:contribution}`, and the `:contribution` trigger only fires `:decide`
   hooks."
  [spec]
  (let [bad (fn [msg] (err/raise :action/invalid-hook (str "invalid hook spec: " msg) {:spec (pr-str (dissoc spec :run))}))]
    (when-not (map? spec)
      (err/raise :action/invalid-hook (str "a hook spec is a map, got " (pr-str spec)) {:spec (pr-str spec)}))
    (when-let [extra (seq (remove #{:on :when :effect :scope :run :class :projection} (keys spec)))]
      (bad (str "unknown keys " (pr-str (vec (sort extra))))))
    (let [on (:on spec)]
      (when-not (and (set? on) (seq on) (every? hook-triggers on))
        (bad (str ":on must be a non-empty set of " (pr-str (sort hook-triggers)) ", got " (pr-str on)))))
    (when-not (contains? hook-effects (:effect spec))
      (bad (str ":effect must be one of " (pr-str (sort hook-effects)) ", got " (pr-str (:effect spec)))))
    (when-not (contains? hook-scopes (:scope spec))
      (bad (str ":scope must be one of " (pr-str (sort hook-scopes)) ", got " (pr-str (:scope spec)))))
    (when (and (or (contains? spec :class) (contains? spec :projection))
               (not= :decide (:effect spec)))
      (bad ":class and :projection are only valid on :decide hooks"))
    (when (and (contains? spec :class) (contains? spec :projection))
      (bad "a :decide hook cannot set both :class and :projection"))
    (when (and (= :decide (:effect spec)) (not= #{:contribution} (:on spec)))
      (bad (str "a :decide hook (a contribution policy) has :on #{:contribution}, got " (pr-str (:on spec)))))
    (when (and (contains? (:on spec) :contribution) (not= :decide (:effect spec)))
      (bad (str ":contribution fires only a :decide hook, got :effect " (pr-str (:effect spec)))))
    (when (and (#{:observe :propose :decide} (:effect spec)) (not= :calculate (:scope spec)))
      (err/raise :action/out-of-scope
                 (str "an " (name (:effect spec)) " hook may only have :scope :calculate, got " (pr-str (:scope spec)))
                 {:effect (:effect spec) :scope (:scope spec) :spec (pr-str (dissoc spec :run))}))
    (when (and (contains? spec :when) (not (or (vector? (:when spec)) (map? (:when spec)))))
      (bad (str ":when must be a Datalog query, a vector or a map, got " (pr-str (:when spec)))))
    (when-not (fn? (:run spec))
      (bad (str ":run must be a function (fn [ctx] ...), got " (pr-str (:run spec)))))
    (cond-> spec
      (contains? spec :class) (assoc :class (try (name-str (:class spec) ":class")
                                                 (catch clojure.lang.ExceptionInfo e
                                                   (bad (ex-message e)))))
      (contains? spec :projection) (assoc :projection (try (name-str (:projection spec) ":projection")
                                                           (catch clojure.lang.ExceptionInfo e
                                                             (bad (ex-message e))))))))

(defn- apply-def-hook
  "Registers a declared hook `{:name :doc :spec :context :at :how :by}` under
   `:hooks`, its spec without the `:run` function (the session keeps it);
   raises `:action/invalid-hook` on a blank docstring or an invalid spec."
  [db {:keys [name doc spec context at] :as op}]
  (let [hook-name (name-str name "hook name")
        prov (provenance op)]
    (when-not (and (string? doc) (not (str/blank? doc)))
      (err/raise :action/invalid-hook (str "hook `" hook-name "` requires a non-empty docstring")
                 {:name hook-name :at at}))
    (let [checked (check-hook-spec spec)]
      (assoc-in db [:hooks hook-name]
                (merge {:name hook-name :doc doc :spec (dissoc checked :run) :context (opt-context context) :at at}
                       prov)))))

(defn- apply-def-context
  "Registers the metadata of context `:context` under `:contexts`: today its
   `:iri`, the namespace IRI its terms expand to (`(ns vocab.prov {:iri
   \"http://www.w3.org/ns/prov#\"})`, docs/v2/drafts/diseno-modelo-semantico-del-grafo.md
   §4.4). Raises `:db/invalid-op` when `:iri` is not a non-blank string."
  [db {:keys [context iri at] :as op}]
  (let [ctx-str (name-str context "context")
        prov (provenance op)]
    (when-not (and (string? iri) (not (str/blank? iri)))
      (err/raise :db/invalid-op (str "the :iri of context `" ctx-str "` must be a non-blank string, got " (pr-str iri))
                 {:op op}))
    (assoc-in db [:contexts ctx-str] (merge {:context ctx-str :iri iri :at at} prov))))

(defn- apply-def-store-namespace
  "Registers the single project-wide store namespace `{:prefix :iri :context :at}`.
   Raises `:declare/duplicate-namespace` if already declared."
  [db {:keys [prefix iri context at] :as op}]
  (let [p (name-str prefix "store-namespace prefix")
        prov (provenance op)]
    (when-not (and (string? iri) (not (str/blank? iri)))
      (err/raise :db/invalid-op (str "the :iri of store-namespace `" p "` must be a non-blank string") {:op op}))
    (when-let [existing (:store-namespace db)]
      (err/raise :declare/duplicate-namespace
                 (str "store-namespace already declared as `" (:prefix existing) "`")
                 {:existing existing :prefix p :at at}))
    (assoc db :store-namespace (merge {:prefix p :iri iri :context (opt-context context) :at at} prov))))

(defn- apply-def-store-link
  "Registers an external store link `{:prefix :iri :context :at}` under `:store-links`."
  [db {:keys [prefix iri context at] :as op}]
  (let [p (name-str prefix "store-link prefix")
        prov (provenance op)]
    (when-not (and (string? iri) (not (str/blank? iri)))
      (err/raise :db/invalid-op (str "the :iri of store-link `" p "` must be a non-blank string") {:op op}))
    (assoc-in db [:store-links p] (merge {:prefix p :iri iri :context (opt-context context) :at at} prov))))

(defn- apply-retract-by
  "Removes every proposition from `db` whose `:how` matches (when given) and
   whose `:by` starts with `:by-prefix`, rebuilding `:prop-index`."
  [db {:keys [how by-prefix] :as op}]
  (when-not (and (string? by-prefix) (not (str/blank? by-prefix)))
    (err/raise :db/invalid-op (str ":retract-by requires non-blank :by-prefix, got " (pr-str by-prefix)) {:op op}))
  (let [kept (into []
                   (remove (fn [p]
                             (and (or (nil? how) (= how (:how p)))
                                  (string? (:by p))
                                  (str/starts-with? (:by p) by-prefix))))
                   (:propositions db))
        idx (into {} (map-indexed (fn [i p] [(:id p) i]) kept))]
    (assoc db :propositions kept :prop-index idx)))

(def projection-placements
  "Valid `:placement` locations of a document projection field."
  #{:frontmatter :section :title})

(defn- normalize-edit-policy
  "Validates and normalizes `:edit-policy` on a `def-projection` spec."
  [bad ep]
  (let [decisions #{:accept :propose :discard}]
    (cond
      (keyword? ep)
      (do
        (when-not (contains? decisions ep)
          (bad (str ":edit-policy keyword must be one of " (pr-str (sort decisions)) ", got " (pr-str ep))))
        {:decision ep})

      ;; an ODRL policy declared as propositions (decision 35 onto the shipped
      ;; vocab.odrl, 2026-12-15): {:policy "P"}, resolved by kimun.graph.odrl
      (and (map? ep) (contains? ep :policy))
      (do
        (when-let [extra (seq (remove #{:policy :reason :allow-direct?} (keys ep)))]
          (bad (str ":edit-policy with :policy has unknown keys " (pr-str (vec (sort extra))))))
        (when-not (and (string? (:policy ep)) (not (str/blank? (:policy ep))))
          (bad ":edit-policy :policy must be the term of an odrl:Policy, as a non-blank string"))
        (when (and (contains? ep :allow-direct?) (not (boolean? (:allow-direct? ep))))
          (bad ":edit-policy :allow-direct? must be a boolean"))
        (cond-> {:policy (:policy ep)}
          (:reason ep) (assoc :reason (:reason ep))
          (contains? ep :allow-direct?) (assoc :allow-direct? (:allow-direct? ep))))

      (map? ep)
      (do
        (when-let [extra (seq (remove #{:decision :reason :allow-direct?} (keys ep)))]
          (bad (str ":edit-policy has unknown keys " (pr-str (vec (sort extra))))))
        (let [d (:decision ep)]
          (when-not (contains? decisions d)
            (bad (str ":edit-policy :decision must be one of " (pr-str (sort decisions)) ", got " (pr-str d))))
          (when (and (contains? ep :reason)
                     (not (and (string? (:reason ep)) (not (str/blank? (:reason ep))))))
            (bad ":edit-policy :reason must be a non-blank string"))
          (when (and (contains? ep :allow-direct?) (not (boolean? (:allow-direct? ep))))
            (bad ":edit-policy :allow-direct? must be a boolean"))
          (cond-> {:decision d}
            (:reason ep) (assoc :reason (:reason ep))
            (contains? ep :allow-direct?) (assoc :allow-direct? (:allow-direct? ep)))))

      :else
      (bad (str ":edit-policy must be :accept|:propose|:discard, a policy map, or {:policy odrl-policy-term}, got " (pr-str ep))))))

(defn check-projection-spec
  "Validates and normalizes `{:class C :shape S :template str :fields {path opts}
   :edit-policy ...}` for `(def-projection ...)` or raises `:projection/invalid`."
  [spec]
  (let [bad (fn [msg]
              (err/raise :projection/invalid (str "invalid projection spec: " msg) {:spec spec}))]
    (when-not (map? spec)
      (bad (str "must be a map, got " (pr-str spec))))
    (when-let [extra (seq (remove #{:class :shape :template :fields :edit-policy} (keys spec)))]
      (bad (str "unknown keys " (pr-str (vec (sort extra))))))
    (when-not (:class spec) (bad ":class is required"))
    (when-not (:shape spec) (bad ":shape is required"))
    (let [cls (name-str (:class spec) ":class")
          shp (name-str (:shape spec) ":shape")
          tpl (:template spec)
          fields (:fields spec)
          edit-policy (when (contains? spec :edit-policy)
                        (normalize-edit-policy bad (:edit-policy spec)))]
      (when-not (and (string? tpl) (not (str/blank? tpl)))
        (bad ":template must be a non-blank string"))
      (when-not (map? fields)
        (bad ":fields must be a map of property-path -> {:placement ...}"))
      (let [norm-fields
            (into {}
                  (for [[p fspec] fields
                        :let [p-str (name-str p "field path")]]
                    (do
                      (when-not (map? fspec)
                        (bad (str "field `" p-str "` spec must be a map, got " (pr-str fspec))))
                      (when-let [f-extra (seq (remove #{:placement :title :key} (keys fspec)))]
                        (bad (str "field `" p-str "` has unknown keys " (pr-str (vec (sort f-extra))))))
                      (when-not (contains? projection-placements (:placement fspec))
                        (bad (str "field `" p-str "` requires :placement in " (pr-str (sort projection-placements))
                                  ", got " (pr-str (:placement fspec)))))
                      (when (and (contains? fspec :title) (not (string? (:title fspec))))
                        (bad (str "field `" p-str "` :title must be a string")))
                      (when (and (contains? fspec :key)
                                 (not (and (string? (:key fspec)) (not (str/blank? (:key fspec))))))
                        (bad (str "field `" p-str "` :key must be a non-blank string")))
                      [p-str fspec])))]
        (cond-> {:class cls
                 :shape shp
                 :template tpl
                 :fields norm-fields}
          edit-policy (assoc :edit-policy edit-policy))))))

(defn- apply-def-projection
  "Registers a declared document projection `{:name :doc :spec :context :at :how :by}`
   under `:projections`; raises `:projection/invalid` on a blank docstring or invalid spec."
  [db {:keys [name doc spec context at] :as op}]
  (let [proj-name (name-str name "projection name")
        prov (provenance op)]
    (when-not (and (string? doc) (not (str/blank? doc)))
      (err/raise :projection/invalid (str "projection `" proj-name "` requires a non-empty docstring")
                 {:name proj-name :at at}))
    (let [norm-spec (check-projection-spec spec)]
      (assoc-in db [:projections proj-name]
                (merge {:name proj-name :doc doc :spec norm-spec :context (opt-context context) :at at}
                       prov)))))

(defn- apply-op
  "Applies one transaction operation map to `db`."
  [db host op]
  (when-not (map? op)
    (err/raise :db/invalid-op
               (str "transaction op must be a map, got " (pr-str op))
               {:op op}))
  (case (:op op)
    :def-relation        (apply-def-relation db op)
    :assert              (apply-assert db host op)
    :retract-by          (apply-retract-by db op)
    :def-type            (apply-def-type db op)
    :bind-type           (apply-bind-type db host op)
    :def-plugin          (apply-def-plugin db op)
    :def-command         (apply-def-command db op)
    :def-view            (apply-def-view db op)
    :def-projection      (apply-def-projection db op)
    :def-hook            (apply-def-hook db op)
    :def-context         (apply-def-context db op)
    :def-store-namespace (apply-def-store-namespace db op)
    :def-store-link      (apply-def-store-link db op)
    (err/raise :db/invalid-op
               (str "unknown transaction op: " (pr-str (:op op)))
               {:op op})))

(defn transact
  "Applies an ordered sequence of `ops` to immutable `db` under `host`, returning
   the updated database value. Raises `:db/*` on invalid operations."
  [db host ops]
  (reduce (fn [cur op] (apply-op cur host op)) db ops))

(defn prop-source-file
  "Returns the originating file path of proposition `p` for incremental engine
   deltas: `:at :file` when `:declared`, else `:source :path` (falling back to
   `:at :file`), or nil."
  [p]
  (if (= :declared (:how p))
    (get-in p [:at :file])
    (or (get-in p [:source :path]) (get-in p [:at :file]))))

(defn retract-source-files
  "Returns `db` with every `:observed` proposition originating from a path in
   `paths` removed and `:prop-index` rebuilt cleanly (leaving `:declared`
   propositions untouched)."
  [db paths]
  (let [drop-set (set paths)]
    (if (empty? drop-set)
      db
      (let [kept (into []
                       (remove (fn [p]
                                 (and (= :observed (:how p))
                                      (contains? drop-set (prop-source-file p)))))
                       (:propositions db))
            idx (into {} (map-indexed (fn [i p] [(:id p) i])) kept)]
        (assoc db :propositions kept :prop-index idx)))))

(defn relations
  "Returns the registered relations map of `db`."
  [db]
  (:relations db))

(defn views
  "Returns the declared views of `db` as a vector of `{:name :doc :spec
   :context :at}` sorted by name."
  [db]
  (vec (sort-by :name (vals (:views db)))))

(defn projections
  "Returns the declared document projections of `db` as a vector of
   `{:name :doc :spec :context :at :how :by}` sorted by name."
  [db]
  (vec (sort-by :name (vals (:projections db)))))

(defn contexts
  "Returns the context metadata of `db`, context name → `{:context :iri :at :how
   :by}` (only the contexts whose `ns` declares an `:iri`)."
  [db]
  (or (:contexts db) {}))

(defn store-namespace
  "Returns the declared store namespace `{:prefix :iri :context :at :how :by}`
   of `db`, or nil."
  [db]
  (:store-namespace db))

(defn store-links
  "Returns the external store links map `prefix -> {:prefix :iri :context :at
   :how :by}` of `db`."
  [db]
  (or (:store-links db) {}))

(defn types
  "Returns the registered universal types map of `db`."
  [db]
  (:types db))

(defn plugins
  "Returns the registered plugin descriptors map of `db`."
  [db]
  (:plugins db))

(defn hooks
  "Returns the declared hooks of `db` as a vector of `{:name :doc :spec
   :context :at :how :by}` sorted by name (the spec has no `:run`)."
  [db]
  (vec (sort-by :name (vals (:hooks db)))))

(defn commands
  "Returns the registered command descriptors map of `db`, optionally filtered
   to `plugin`."
  ([db] (:commands db))
  ([db plugin]
   (let [p-str (name-str plugin "plugin name")]
     (into {} (filter (fn [[_ v]] (= p-str (:plugin v)))) (:commands db)))))

(defn summary
  "Returns counts of relations, propositions, types, type-bindings, plugins, and
   commands in `db`."
  [db]
  {:relations     (count (:relations db))
   :propositions  (count (:propositions db))
   :types         (count (:types db))
   :type-bindings (count (:type-bindings db))
   :plugins       (count (:plugins db))
   :commands      (count (:commands db))})

(defn- sides
  "`[[:a node] [:b node]]` of proposition `p`."
  [p]
  [[:a (:a p)] [:b (:b p)]])

(defn- term-of
  "Extracts term string when `node` is `{:term s}`, else nil."
  [node]
  (when (and (map? node) (contains? node :term))
    (:term node)))

(defn terms
  "Lists every term written in `db` sorted by name, including implicit
   `rdfs:subClassOf` / dotted ancestors with `:count 0` and `:implicit true`."
  [db]
  (let [props (:propositions db)
        hidx (hierarchy/db-index db)
        written (frequencies (mapcat (fn [p] (distinct (keep (comp term-of second) (sides p)))) props))
        all (into (set (keys written)) (mapcat #(hierarchy/ancestors hidx %)) (keys written))]
    (vec (for [t (sort all)]
           {:term      t
            :count     (get written t 0)
            :ancestors (hierarchy/ancestors hidx t)
            :implicit  (not (contains? written t))}))))

(defn- prop-id-target
  "Extracts a proposition ID string when `target`/`opts` requests a proposition
   lookup, else nil."
  [target opts]
  (cond
    (and (map? target) (contains? target :proposition))
    (str (:proposition target))

    (string? (:proposition opts))
    (:proposition opts)

    (true? (:proposition opts))
    (str target)

    (= :proposition (:kind opts))
    (str target)

    :else nil))

(defn- about-proposition
  "Queries `db` for proposition `prop-id` and all propositions referencing it."
  [db prop-id]
  (let [props (:propositions db)
        idx (get-in db [:prop-index prop-id])
        record (when (some? idx) (nth props idx))
        refs (vec (for [p props
                        [side node] (sides p)
                        :when (and (map? node) (= prop-id (:proposition node)))]
                    {:via :proposition
                     :proposition p
                     :side side
                     :about prop-id
                     :other (if (= side :a) (:b p) (:a p))}))]
    {:proposition        prop-id
     :levels             1
     :proposition-record record
     :target-proposition record
     :results            refs}))

(defn about
  "Queries `db` by term (string/symbol) or proposition ID (`{:proposition id}`
   map, `{:proposition id}` option, or `:kind :proposition`)."
  ([db target] (about db target {}))
  ([db target opts]
   (if-let [prop-id (prop-id-target target opts)]
     (about-proposition db prop-id)
     (let [target-str (str target)
           exact? (boolean (:exact opts))
           hidx (hierarchy/db-index db)
           props (:propositions db)
           direct (vec (for [p props
                             [side node] (sides p)
                             :let [t (term-of node)]
                             :when (and t (hierarchy/descends? hidx target-str exact? t))]
                         {:via :term
                          :proposition p
                          :side side
                          :matched t
                          :other (if (= side :a) (:b p) (:a p))}))
           ids (set (map (comp :id :proposition) direct))
           via (vec (for [p props
                          :when (not (contains? ids (:id p)))
                          [side node] (sides p)
                          :let [id (when (map? node) (:proposition node))]
                          :when (contains? ids id)]
                      {:via :proposition
                       :proposition p
                       :side side
                       :about id
                       :other (if (= side :a) (:b p) (:a p))}))]
       {:term target-str :exact exact? :levels 1 :results (into direct via)}))))

(defn- clean-path
  "Normalizes file path `p` by converting backslashes and stripping leading `./`."
  [p]
  (-> (str p)
      (str/replace "\\" "/")
      (str/replace #"^(\./)+" "")))

(defn about-path
  "Queries `db` for everything known about file `path`: anchors, generated
   paths, `:files` globs matched with `(match-glob-fn pattern path)`, and
   `:sources`."
  [db path match-glob-fn]
  (let [path (clean-path path)
        props (:propositions db)]
    {:path path
     :results
     (into
      (vec (for [p props
                 [side node] (sides p)
                 :let [other (if (= side :a) (:b p) (:a p))
                       a (when (map? node) (:anchor node))
                       pat (when (map? node) (:files node))
                       g (when (map? node) (:generated node))]
                 row [(when (and a (= path (clean-path (:path a))))
                        {:via :anchor :proposition p :side side :locator (:locator a) :other other})
                      (when (and g (= path (clean-path (:path g))))
                        {:via :generated :proposition p :side side :other other})
                      (when (and (string? pat) match-glob-fn (match-glob-fn (clean-path pat) path))
                        {:via :files :pattern pat :proposition p :side side :other other})]
                 :when row]
             row))
      (for [p props
            :when (some #(= path (clean-path (:path %))) (:sources p))]
        {:via :source :proposition p}))}))

(defn- isa-binding
  "The type binding an asserted `isa` proposition makes: `target` is of class `type`.
   A node may be bound to several classes at once, one per `(isa X C)` (or per reader that
   says so); class membership asserted in a declaration is as much a binding as `:bind-type`."
  [p]
  (when (and (= "isa" (last (str/split (str (:r p)) #"/"))) (map? (:b p)) (string? (:term (:b p))))
    (let [target (:a p)]
      (merge {:target target
              :type (:term (:b p))
              :kind (types/node-kind target)
              :context (:context p)
              :at (:at p)}
             (select-keys p [:how :by])))))

(defn type-bindings
  "Every type binding of `db`: the ones `:bind-type` recorded, then the ones the asserted `isa`
   propositions make, one per `[target type]` (a recorded binding wins over the assertion it
   also makes). A node may be bound to several classes at once, one per `(isa X C)`; a class
   membership a reader emits is a binding as much as one the REPL's `(type …)` records."
  [db]
  (let [recorded (vals (:type-bindings db))
        key-of (fn [e] [(pr-str (:target e)) (:type e)])
        seen (atom (into #{} (map key-of) recorded))
        derived (reduce (fn [acc p]
                          (if-let [e (isa-binding p)]
                            (let [k (key-of e)]
                              (if (@seen k) acc (do (swap! seen conj k) (conj acc e))))
                            acc))
                        [] (:propositions db))]
    (vec (concat recorded derived))))

(defn typed-nodes
  "Lists bound typed targets from `db`, optionally filtered by `rdfs:subClassOf`
   / dotted `:type` hierarchy or target `:kind`."
  ([db] (typed-nodes db {}))
  ([db {:keys [type kind]}]
   (let [type-str (when (some? type) (name-str type "type"))
         hidx (when type-str (hierarchy/db-index db))]
     (vec (for [entry (type-bindings db)
                :when (and (or (nil? type-str)
                               (hierarchy/descends? hidx type-str false (:type entry)))
                           (or (nil? kind)
                               (= kind (:kind entry))))]
            entry)))))

(defn- wildcard?
  "True when pattern value `v` acts as a wildcard (`nil`, `:_`, or `'_`)."
  [v]
  (or (nil? v) (= :_ v) (= '_ v)))

(defn- match-node?
  "Matches proposition `node` against pattern `pat` (`exact?` disables subclass
   hierarchy matching under `hidx`)."
  [hidx pat exact? node]
  (cond
    (wildcard? pat)
    true

    (or (string? pat) (symbol? pat))
    (let [s (str pat)]
      (or (and (map? node) (contains? node :term)
               (hierarchy/descends? hidx s (boolean exact?) (:term node)))
          (and (string? node) (= node s))))

    (and (map? pat) (contains? pat :term))
    (and (map? node) (contains? node :term)
         (hierarchy/descends? hidx (str (:term pat)) (boolean exact?) (:term node)))

    :else
    (= node pat)))

(defn q
  "Queries `db` by a pattern map `{:r :a :b :context :exact}` (with `nil` or `:_`
   wildcards and `rdfs:subClassOf` hierarchy matching unless `:exact true`). Extra
   `inputs` are ignored; Datalog queries go through
   `kimun.kernel.query.datalog/datalog-q`."
  [db pattern & _inputs]
  (let [{:keys [r a b context exact]} (or pattern {})
        r-pat (when-not (wildcard? r) (name-str r "relation"))
        ctx-pat (when-not (wildcard? context) (name-str context "context"))
        hidx (hierarchy/db-index db)]
    (vec (for [p (:propositions db)
               :when (and (or (nil? r-pat) (= (:r p) r-pat))
                          (or (nil? ctx-pat) (= (:context p) ctx-pat))
                          (match-node? hidx a exact (:a p))
                          (match-node? hidx b exact (:b p)))]
           p))))
