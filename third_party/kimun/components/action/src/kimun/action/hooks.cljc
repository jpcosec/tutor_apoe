(ns kimun.action.hooks
  "Acción, second cut (docs/v2/principios.md; SLDB spec abiertos/hooks.md,
   Definición): a hook is a declared node with an author that carries
   something executable, what fires it (`:on`), its condition (`:when`) and its
   effect. This module does three things and nothing more: it evaluates the
   condition with Consulta (`kimun.kernel.query.datalog`), runs the executable
   part through the port `kimun.kernel.ports.exec` (received as an argument,
   never evaluated here), and returns the result as facts with their origin.

   Its four gates, all said in the hook itself:
   1. the condition: with a `:when` whose Datalog answer is empty the hook
      does not run (`{:status :skipped :reason :condition-false}`);
   2. the author: everything the hook produces carries `:by \"hook <name>
      (declared by <by>)\"`, «sin autor» when its declaration has no `:by`;
   3. the scope: a hook answers only what its effect allows; rejecting from a
      `:calculate` hook, or writing from a `:calculate`-scoped one, is
      `:action/out-of-scope`;
   4. the origin: what a hook calculates is `:how :calculated`, what it observes
      `:how :observed` (an anchored value with the fingerprint of its part), what
      it proposes `:how :proposed` with its `:why`; never `:declared`.

   What fires a hook: `:manual`, `:before-write` and, since the second cut,
   `:anchor-changed` (`on-support`: once per node Sostén finds `:moved` or
   `:loose`, that node as the subject). A hook never runs because of a query:
   only by `run!` (an explicit manual call, a write that was asked for, or an
   explicit `react`).

   A person in the middle, without standing in the way: a proposal waits until
   someone declares it (`accept-proposal` in `kimun.ops.sdk`) or dismisses it
   (`dismissal`); `proposals` lists the pending ones of a db. Nothing is deleted.
   The SDK keeps proposals and decisions in the contribution log
   (`kimun.kernel.action.contributions`), which survives a reload.

   A contribution policy is a `:decide` hook fired by `:contribution`
   (`decide`): it answers `{:decision :accept|:propose|:discard :reason s}`
   over a model's contribution; with none, or with a `:when` that answers
   nothing or fails, the contribution is proposed. At most one is declared
   (`check-policy!`)."
  (:refer-clojure :exclude [run!])
  (:require [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.graph.interface.db :as db]
            [kimun.graph.interface.literal :as literal]
            [kimun.graph.interface.types :as types]
            [kimun.ports.interface.default :as default-host]
            [kimun.ports.interface.exec :as exec]
            [kimun.query.interface.datalog :as datalog]))

(defn event-type
  "The trigger keyword of `event`: the keyword itself or the `:type` of an
   event map."
  [event]
  (if (keyword? event) event (:type event)))

(defn select
  "The hooks of `db` whose `:on` contains the type of `event` (a keyword such
   as `:manual` or `:before-write`, or an event map with `:type`), sorted by
   name."
  [db event]
  (let [t (event-type event)]
    (filterv #(contains? (get-in % [:spec :on]) t) (db/hooks db))))

(defn origin
  "The `:by` of everything `hook` produces: `\"hook <name> (declared by <by>)\"`,
   «sin autor» when its declaration carries no `:by`."
  [hook]
  (str "hook " (:name hook) " (declared by " (or (:by hook) "sin autor") ")"))

(defn- query-inputs
  "The `:in` of Datalog query `q` (a vector or a map), nil when it has none."
  [q]
  (if (map? q)
    (:in q)
    (let [after (drop-while #(not= :in %) q)]
      (when (seq after)
        (vec (take-while (complement keyword?) (rest after)))))))

(defn takes-subject?
  "True when the Datalog query `q` declares `?subject` among its `:in` inputs
   (`:in $ ?subject`): the condition then receives the event subject."
  [q]
  (boolean (some #{'?subject} (query-inputs q))))

(defn- condition-holds?
  "True when `hook` has no `:when`, or its Datalog query over `db` answers
   something non-empty; a query that declares `:in $ ?subject` receives
   `subject` as that input."
  [db hook subject]
  (let [q (get-in hook [:spec :when])]
    (or (nil? q)
        (let [res (if (takes-subject? q)
                    (datalog/datalog-q db q subject)
                    (datalog/datalog-q db q))]
          (not (or (nil? res) (and (coll? res) (empty? res))))))))

(defn- bad-result
  "Raises `:action/bad-result` for `hook` with message `msg`."
  [hook msg result]
  (err/raise :action/bad-result (str "hook `" (:name hook) "`: " msg)
             {:hook (:name hook) :result (pr-str result)}))

(defn- out-of-scope
  "Raises `:action/out-of-scope` for `hook` with message `msg`."
  [hook msg result]
  (err/raise :action/out-of-scope (str "hook `" (:name hook) "`: " msg)
             {:hook (:name hook) :effect (get-in hook [:spec :effect])
              :scope (get-in hook [:spec :scope]) :result (pr-str result)}))

(defn- relation-name
  "The relation name of `r` for `hook` in `db`: a bare name that the hook's
   context defines resolves to `<context>/<r>`."
  [db hook r]
  (let [s (cond (string? r) r
                (symbol? r) (str r)
                (keyword? r) (subs (str r) 1)
                :else nil)
        ctx (:context hook)]
    (when-not (and s (not (str/blank? s)))
      (bad-result hook (str "a relation must be a non-blank name, got " (pr-str r)) r))
    (if (and ctx (not (str/includes? s "/")) (contains? (db/relations db) (str ctx "/" s)))
      (str ctx "/" s)
      s)))

(defn- node-of
  "The tagged node of value `v` produced by `hook`: a symbol is a term."
  [hook v]
  (let [n (if (symbol? v) {:term (str v)} v)]
    (when (= :unknown (types/node-kind n))
      (bad-result hook (str "a node must be a term (symbol), a scalar or a tagged node, got " (pr-str v)) v))
    n))

(defn- calculated
  "The propositions `[[r a b] ...]` of `result` as maps `{:r :a :b :context
   :how :calculated :by}` with the origin of `hook`."
  [db hook result]
  (let [ps (:propositions result)
        by (origin hook)]
    (when-not (or (nil? ps) (sequential? ps))
      (bad-result hook (str ":propositions must be a sequence of [r a b], got " (pr-str ps)) result))
    (mapv (fn [p]
            (when-not (and (sequential? p) (= 3 (count p)))
              (bad-result hook (str "a proposition is [r a b], got " (pr-str p)) result))
            (let [[r a b] p]
              {:r (relation-name db hook r)
               :a (node-of hook a)
               :b (node-of hook b)
               :context (:context hook)
               :how :calculated
               :by by}))
          ps)))

(defn- observed
  "The observations `{:observed [{:r r :a a :value v} ...]}` of `result` as maps
   `{:r :a :b :context :how :observed :by}` with the origin of `hook`. A value
   that is an anchor (`(at ...)`, a map with `:anchor`) is the endpoint itself
   and carries `:fingerprint`, the hash `fingerprint` gives of its part now (the
   one anchoring computes); an anchor it cannot resolve is `:action/bad-result`."
  [db hook result fingerprint]
  (let [os (:observed result)
        by (origin hook)]
    (when-not (sequential? os)
      (bad-result hook (str ":observed must be a sequence of {:r :a :value}, got " (pr-str os)) result))
    (mapv (fn [o]
            (when-not (and (map? o) (contains? o :r) (contains? o :a) (contains? o :value))
              (bad-result hook (str "an observation is {:r r :a a :value v}, got " (pr-str o)) result))
            (when-let [extra (seq (remove #{:r :a :value} (keys o)))]
              (bad-result hook (str "unknown keys in an observation " (pr-str (vec (sort extra)))) result))
            (let [v (:value o)
                  b (node-of hook v)
                  anchored? (= :anchor (types/node-kind b))
                  h (when anchored? (when fingerprint (fingerprint b)))]
              (when (and anchored? (not (string? h)))
                (bad-result hook (str "the anchored value " (pr-str v) " does not resolve: it has no fingerprint") result))
              (cond-> {:r (relation-name db hook (:r o))
                       :a (node-of hook (:a o))
                       :b b
                       :context (:context hook)
                       :how :observed
                       :by by}
                anchored? (assoc :fingerprint h))))
          os)))

(defn- proposed
  "The proposals `{:propositions [[r a b] ...] :why s}` of `result` as maps
   `{:id :r :a :b :context :how :proposed :by :why}` with the origin of `hook`,
   `:id` being the one `kimun.kernel.graph.db` gives them under `host`."
  [db hook result host]
  (let [why (:why result)]
    (when-not (and (string? why) (not (str/blank? why)))
      (bad-result hook (str "a proposal says why: :why must be a non-blank string, got " (pr-str why)) result))
    (mapv (fn [p]
            (let [p (assoc p :how :proposed :why why)]
              (assoc p :id (db/proposition-id host p))))
          (calculated db hook result))))

(def ^:private effect-keys
  "The keys of a hook's answer that belong to each effect."
  {:calculate #{:propositions}
   :observe #{:observed}
   :propose #{:propositions :why}
   :reject #{:reject :propositions}})

(declare judge-effect)

(def decisions
  "What a contribution policy (a `:decide` hook) may answer: `:accept` (it is
   declared by its model), `:propose` (it waits for a person) or `:discard` (it
   does not enter the graph)."
  #{:accept :propose :discard})

(defn- judge-decision
  "The answer of `run!` for the raw `result` of the `:decide` hook `hook`:
   `{:status :decided :decision d :reason s ...}`; anything but `{:decision
   :accept|:propose|:discard :reason s}` is `:action/bad-result`."
  [hook result base]
  (let [{:keys [decision reason]} (when (map? result) result)]
    (when-not (and (map? result)
                   (= #{:decision :reason} (set (keys result)))
                   (contains? decisions decision)
                   (string? reason) (not (str/blank? reason)))
      (bad-result hook (str "a policy answers {:decision :accept|:propose|:discard :reason s}, got " (pr-str result)) result))
    (assoc base :status :decided :decision decision :reason reason)))

(defn- judge
  "Applies the scope gate to the raw `result` of `hook` and turns it into the
   answer of `run!`."
  [db hook result opts]
  (let [effect (get-in hook [:spec :effect])
        base {:hook (:name hook) :effect effect :by (origin hook)}]
    (if (= :decide effect)
      (judge-decision hook result base)
      (judge-effect db hook result opts base))))

(defn- judge-effect
  "`judge` for every effect but `:decide`."
  [db hook result {:keys [fingerprint host]} base]
  (let [{:keys [effect scope]} (:spec hook)]
    (when-not (or (nil? result) (map? result))
      (bad-result hook (str "a hook returns a map ({:propositions [...]}, {:observed [...]}, {:propositions [...] :why s} or {:reject reason}), got " (pr-str result)) result))
    (when-let [extra (seq (remove #{:propositions :observed :why :reject :write} (keys result)))]
      (bad-result hook (str "unknown keys in the result " (pr-str (vec (sort extra)))) result))
    (when (contains? result :write)
      (if (= :calculate scope)
        (out-of-scope hook "its scope is :calculate: it may not write" result)
        (bad-result hook "writing is not part of this cut of Acción" result)))
    (when (#{:observe :propose} effect)
      (when-not (= :calculate scope)
        (out-of-scope hook (str "an " (name effect) " hook may only have :scope :calculate") result)))
    (when (and (some? (:reject result)) (not= :reject effect))
      (out-of-scope hook (str "its effect is " (pr-str effect) ": it may not reject a write") result))
    (when-let [beyond (seq (remove (conj (effect-keys effect) :reject :write) (filter #(some? (get result %)) (keys result))))]
      (out-of-scope hook (str "its effect is " (pr-str effect) ": it may not answer " (pr-str (vec (sort beyond)))) result))
    (case effect
      :calculate
      (assoc base :status :calculated :propositions (calculated db hook result))
      :observe
      (assoc base :status :observed
             :propositions (if (nil? (:observed result)) [] (observed db hook result fingerprint)))
      :propose
      (if (empty? (:propositions result))
        (assoc base :status :proposed :propositions [])
        (let [ps (proposed db hook result (or host default-host/host))]
          (assoc base :status :proposed :why (:why result) :propositions ps)))
      :reject
      (let [reason (:reject result)]
        (when (seq (:propositions result))
          (bad-result hook "a :reject hook answers {:reject reason} or {}, not propositions" result))
        (cond
          (nil? reason) (assoc base :status :passed)
          (and (string? reason) (not (str/blank? reason)))
          (assoc base :status :rejected :rejected true :reason reason)
          :else (bad-result hook (str ":reject must be a non-blank reason string, got " (pr-str reason)) result))))))

(defn- call-executor
  "Runs `hook` on `ctx` through `execute` (an `Executor`, or a function of
   `[hook ctx]`); anything it throws, but an `:action/*` error, becomes
   `:action/failed`."
  [execute hook ctx]
  (err/rescue-any
   (fn [e]
     (if (some-> (ex-data e) :type namespace (= "action"))
       (throw e)
       (err/raise :action/failed (str "hook `" (:name hook) "` failed: " (ex-message e))
                  {:hook (:name hook)})))
   (if (fn? execute)
     (execute hook ctx)
     (exec/execute execute hook ctx))))

(defn run!
  "Runs `hook` (a descriptor of `kimun.kernel.graph.db/hooks`) for `event`
   (`{:type :manual|:before-write|:anchor-changed :subject s :text final-text
   :certainty state}`) over `db`, running its code through `:execute`. Raises
   `:action/not-triggered` when the hook's `:on` does not contain the event
   type. Its `:when`, when it declares `:in $ ?subject`, receives the event
   subject. Returns:
   - `{:status :skipped :reason :condition-false :hook :effect :by}` when its
     `:when` answers nothing (the code does not run);
   - for `:calculate`, `{:status :calculated :hook :effect :by :propositions
     [{:r :a :b :context :how :calculated :by}]}`;
   - for `:observe`, `{:status :observed ... :propositions [{:r :a :b :context
     :how :observed :by :fingerprint?}]}`, `:fingerprint` (the hash `opts`
     `:fingerprint`, a function of an anchor node, gives of its part) on those
     whose value is an anchor;
   - for `:propose`, `{:status :proposed ... :why s :propositions [{:id :r :a :b
     :context :how :proposed :by :why}]}`, `:id` the one `db` gives under `opts`
     `:host` (default `kimun.kernel.ports.default/host`);
   - for `:reject`, `{:status :rejected :rejected true :reason s ...}` or
     `{:status :passed ...}`.
   The code receives `{:event :subject :db-summary :text? :certainty?}` and
   returns `{:propositions [[r a b] ...]}`, `{:observed [{:r :a :value}]}`,
   `{:propositions [...] :why s}` or `{:reject reason}` (`{}` or nil: nothing);
   any other answer is `:action/bad-result`, and one beyond the hook's effect or
   scope `:action/out-of-scope`."
  [db hook event {:keys [execute] :as opts}]
  (let [t (event-type event)
        subject (when (map? event) (:subject event))
        base {:hook (:name hook) :effect (get-in hook [:spec :effect]) :by (origin hook)}]
    (when-not (contains? (get-in hook [:spec :on]) t)
      (err/raise :action/not-triggered
                 (str "hook `" (:name hook) "` is not fired by " (pr-str t) "; its :on is " (pr-str (get-in hook [:spec :on])))
                 {:hook (:name hook) :event t}))
    (if-not (condition-holds? db hook subject)
      (assoc base :status :skipped :reason :condition-false)
      (let [ctx (cond-> {:event t
                         :subject subject
                         :db-summary (db/summary db)}
                  (and (map? event) (contains? event :text)) (assoc :text (:text event))
                  (and (map? event) (contains? event :certainty)) (assoc :certainty (:certainty event)))]
        (judge db hook (call-executor execute hook ctx) opts)))))

(defn on-support
  "Runs the `:anchor-changed` hooks of `db` over the certainty map `cert`
   (`kimun.kernel.support.support/certainty`, `{node-ref state}`): once per node
   whose state is `:moved` or `:loose` (by reference) and hook (by name), with
   the event `{:type :anchor-changed :subject node-ref :certainty state}`.
   Returns the answers of `run!`, each with `:subject` and `:certainty`; empty
   when there are no such hooks or nothing moved."
  [db cert opts]
  (let [hs (select db :anchor-changed)]
    (vec (for [[node st] (when (seq hs) (sort-by key cert))
               :when (#{:moved :loose} st)
               hook hs]
           (assoc (run! db hook {:type :anchor-changed :subject node :certainty st} opts)
                  :subject node :certainty st)))))

(defn session-ops
  "The `:assert` ops (`:at nil`, the live session only) of what the hook
   `results` calculated, observed or proposed, with their origin and notes."
  [results]
  (vec (for [r results
             :when (#{:calculated :observed :proposed} (:status r))
             p (:propositions r)]
         (-> p (dissoc :id) (assoc :op :assert :at nil)))))

(def closing-relations
  "The relations of the facts that close a proposal: `action/accepted` (someone
   declared it) and `action/dismissed` (someone dismissed it). Both are
   `:calculated` propositions about the proposal (`{:proposition id}`); nothing
   is deleted."
  #{"action/accepted" "action/dismissed"})

(defn proposals
  "The pending proposals of `db`: its `:proposed` propositions that no
   `closing-relations` fact is about, in the order they were added, as
   `{:id :r :a :b :context :by :why}`."
  [db]
  (let [closed (into #{} (keep #(when (contains? closing-relations (:r %)) (get-in % [:a :proposition])))
                     (:propositions db))]
    (vec (for [p (:propositions db)
               :when (and (= :proposed (:how p)) (not (contains? closed (:id p))))]
           (select-keys p [:id :r :a :b :context :by :why])))))

(defn proposal
  "The pending proposal `id` of `db`, else `:action/unknown-proposal`."
  [db id]
  (or (first (filter #(= id (:id %)) (proposals db)))
      (err/raise :action/unknown-proposal (str "no pending proposal " (pr-str id)) {:id id})))

(defn- closing
  "The `:assert` op of the fact `relation` about proposal `id`: `b` the value,
   `:calculated` by `by`."
  [relation id b by]
  {:op :assert :r relation :a {:proposition id} :b b :how :calculated :by by :at nil})

(defn acceptance
  "The fact that `by` accepted proposal `id`: `(action/accepted prop:id by)`."
  [id by]
  (closing "action/accepted" id by by))

(defn dismissal
  "The fact that `by` dismissed proposal `id` because of `reason` (a non-blank
   string, else `:action/no-reason`): `(action/dismissed prop:id reason)`,
   `:calculated` by `by`."
  [id reason by]
  (when-not (and (string? reason) (not (str/blank? reason)))
    (err/raise :action/no-reason "dismissing a proposal needs a reason" {:id id}))
  (closing "action/dismissed" id reason by))

(defn- endpoint-form
  "The Clojure argument text of node `n` in a declaration, or
   `:action/unsupported-node`."
  [n]
  (case (types/node-kind n)
    :term (:term n)
    :literal (if (literal/typed? n) (literal/form n) (pr-str n))
    :anchor (let [{:keys [path locator]} (:anchor n)]
              (str "(at " (pr-str path) (apply str (map #(str " " (pr-str %)) locator)) ")"))
    :files (str "(files " (pr-str (:files n)) ")")
    (err/raise :action/unsupported-node
               (str "a node like " (pr-str n) " cannot be written in a declaration")
               {:node (pr-str n)})))

(defn proposal-form
  "The declaration text of proposal `p` (`{:r :a :b :context}`): `(r a b)`, the
   relation by its name after the proposal's context when it lives in it."
  [{:keys [r a b context]}]
  (let [rel (if (and context (str/starts-with? r (str context "/")))
              (subs r (inc (count context)))
              r)]
    (str "(" rel " " (endpoint-form a) " " (endpoint-form b) ")")))

(defn guard-write!
  "Runs every `:before-write` hook of `db` (by name) for the write of `text` to
   `subject`, after whatever check the caller already made. The first that
   rejects raises `:action/rejected` with `{:hook name :reason s :subject}`
   and nothing else runs. Returns the results of the hooks that ran (empty
   when there are none)."
  [db subject text opts]
  (reduce (fn [acc hook]
            (let [res (run! db hook {:type :before-write :subject subject :text text} opts)]
              (when (= :rejected (:status res))
                (err/raise :action/rejected
                           (str "hook `" (:name hook) "` rejected the write of " subject ": " (:reason res))
                           {:hook (:name hook) :reason (:reason res) :subject subject}))
              (conj acc res)))
          []
          (select db :before-write)))

(defn policies
  "The contribution policies of `db`: its `:decide` hooks, by name."
  [db]
  (filterv #(= :decide (get-in % [:spec :effect])) (db/hooks db)))

(defn policy-scope-key
  "Scope key of a `:decide` hook: `[:projection p]`, `[:class c]`, or `:global`."
  [hook]
  (let [sp (:spec hook)]
    (cond
      (:projection sp) [:projection (str (:projection sp))]
      (:class sp)      [:class (str (:class sp))]
      :else            :global)))

(defn check-policy!
  "Validates contribution policies in `db`: each scope (`:global`,
   `[:class c]`, or `[:projection p]`) may have at most one `:decide` hook,
   raising `:action/ambiguous-policy` if a scope declares more than one.
   Returns the global `:decide` hook of `db`, or nil."
  [db]
  (let [grouped (group-by policy-scope-key (policies db))]
    (doseq [[scope hs] (sort-by (comp pr-str key) grouped)
            :when (> (count hs) 1)]
      (err/raise :action/ambiguous-policy
                 (str "more than one contribution policy (:decide hook) is declared for "
                      (pr-str scope) ": " (str/join ", " (map :name hs)) "; declare at most one per scope")
                 (cond-> {:hooks (mapv :name hs)}
                   (not= :global scope) (assoc :scope scope))))
    (first (get grouped :global))))

(def no-policy
  "The `:decided-by` of a decision no policy made: with no `:decide` hook a
   contribution waits for a person (nothing is accepted alone by default)."
  "no policy (kimun default: propose)")

(def ^:private class-relations
  "Relations asserting class membership of a node in `db`."
  #{"isa" "rdf:type" "vocab.rdf/type" "http://www.w3.org/1999/02/22-rdf-syntax-ns#type"})

(defn- class-relation?
  "True when relation `r` asserts class membership (`isa`, `*/isa`,
   `vocab.rdf/type`, or `rdf:type`)."
  [r]
  (let [s (str r)]
    (or (contains? class-relations s)
        (str/ends-with? s "/isa"))))

(defn- node-name-str
  "Extracts term or scalar string from node `x`, or nil."
  [x]
  (cond
    (symbol? x) (str x)
    (and (map? x) (contains? x :term)) (:term x)
    (string? x) x
    :else nil))

(defn- class-matches?
  "True when declared class/projection selector `sel` matches candidate class `c`
   exactly or by local name when unqualified."
  [sel c]
  (let [s (str sel)
        cand (str c)]
    (or (= s cand)
        (and (not (str/includes? s "/"))
             (= s (last (str/split cand #"/" -1))))
        (and (not (str/includes? cand "/"))
             (= cand (last (str/split s #"/" -1)))))))

(defn subject-classes
  "Set of class strings associated with `contribution` from its optional
   `:class` key plus `isa` / `vocab.rdf/type` propositions on `:a` in `db`."
  [db contribution]
  (let [subj (node-name-str (:a contribution))
        explicit (cond
                   (nil? (:class contribution)) #{}
                   (coll? (:class contribution)) (into #{} (keep node-name-str) (:class contribution))
                   :else (if-let [c (node-name-str (:class contribution))] #{c} #{}))
        in-db (if subj
                (into #{}
                      (keep (fn [p]
                              (when (and (class-relation? (:r p))
                                         (= subj (node-name-str (:a p))))
                                (node-name-str (:b p)))))
                      (:propositions db))
                #{})]
    (into explicit in-db)))

(defn policy-for
  "Resolves the effective contribution/editing policy descriptor for
   `contribution` against `db` following precedence:
   1. `:decide` hook scoped to a matching `:projection`;
   2. `:decide` hook scoped to a matching `:class`;
   3. matching `def-projection` `:edit-policy`;
   4. global `:decide` hook;
   5. none (`{:kind :none}`).
   Conflicting hooks/projections at the same tier yield `{:kind :ambiguous :reason ...}`."
  [db contribution]
  (check-policy! db)
  (let [ps (policies db)
        classes (subject-classes db contribution)
        explicit-proj (when-let [p (:projection contribution)] (str p))
        matching-projs (->> (db/projections db)
                            (filter (fn [proj]
                                      (if explicit-proj
                                        (= explicit-proj (:name proj))
                                        (let [pc (get-in proj [:spec :class])]
                                          (and pc (some #(class-matches? pc %) classes))))))
                            vec)
        proj-names (into (if explicit-proj #{explicit-proj} #{})
                         (map :name)
                         matching-projs)
        proj-hooks (filterv #(contains? proj-names (str (get-in % [:spec :projection]))) ps)
        class-hooks (filterv (fn [h]
                               (when-let [hc (get-in h [:spec :class])]
                                 (some #(class-matches? hc %) classes)))
                             ps)
        ep-projs (filterv #(some? (get-in % [:spec :edit-policy])) matching-projs)
        global-hook (first (filter #(= :global (policy-scope-key %)) ps))]
    (cond
      (> (count proj-hooks) 1)
      {:kind :ambiguous
       :reason (str "ambiguous projection policies matched (" (str/join ", " (map :name proj-hooks)) "): waits for a person")}

      (= 1 (count proj-hooks))
      {:kind :hook :scope :projection :hook (first proj-hooks)}

      (> (count class-hooks) 1)
      {:kind :ambiguous
       :reason (str "ambiguous class policies matched (" (str/join ", " (map :name class-hooks)) "): waits for a person")}

      (= 1 (count class-hooks))
      {:kind :hook :scope :class :hook (first class-hooks)}

      (> (count ep-projs) 1)
      {:kind :ambiguous
       :reason (str "ambiguous projection edit policies matched (" (str/join ", " (map :name ep-projs)) "): waits for a person")}

      (= 1 (count ep-projs))
      (let [pr (first ep-projs)]
        {:kind :projection-policy
         :projection (:name pr)
         :policy (get-in pr [:spec :edit-policy])})

      global-hook
      {:kind :hook :scope :global :hook global-hook}

      :else
      {:kind :none})))

(defn decide
  "Resolves and executes the effective contribution policy of `db` for
   `contribution` (`policy-for`), supporting per-projection `:decide` hooks,
   per-class `:decide` hooks, `def-projection` `:edit-policy` defaults, and the
   global `:decide` hook. Returns `{:decision :accept|:propose|:discard :reason s
   :decided-by s}`."
  [db contribution opts]
  (let [resolved (policy-for db contribution)]
    (case (:kind resolved)
      :hook
      (let [hook (:hook resolved)
            by (origin hook)
            cond-state (err/rescue-any (fn [e] {:failed (or (ex-message e) (str e))})
                                       (if (condition-holds? db hook contribution) :holds :empty))]
        (cond
          (map? cond-state)
          {:decision :propose :decided-by by
           :reason (str "its condition failed (" (:failed cond-state) "): it waits for a person")}

          (= :empty cond-state)
          {:decision :propose :decided-by by
           :reason "its condition answered nothing: it waits for a person"}

          :else
          (let [ctx {:event :contribution :subject contribution :db-summary (db/summary db)}
                res (judge db hook (call-executor (:execute opts) hook ctx) opts)]
            {:decision (:decision res) :reason (:reason res) :decided-by by})))

      :projection-policy
      (let [{:keys [projection policy]} resolved]
        {:decision (:decision policy)
         :reason (or (:reason policy) (str "projection `" projection "` edit policy"))
         :decided-by (str "projection " projection)})

      :ambiguous
      {:decision :propose
       :reason (:reason resolved)
       :decided-by "ambiguous class policies (kimun default: propose)"}

      {:decision :propose :reason "no contribution policy is declared" :decided-by no-policy})))
