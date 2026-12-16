(ns kimun.scxml.machine
  "State machines of a class as SCXML data (docs/v2/17-estandares.md §4), read
   from the propositions of the graph, checked and evaluated purely.

   A machine is a term of type `vocab.scxml/scxml` (the root element <scxml>).
   An element nested in another is the relation named after the child element
   (`(scxml/state M s)`, `(scxml/final M s)`, `(scxml/transition s t)`,
   `(scxml/assign t a)`) and an attribute the relation named after it
   (`(scxml/initial M s)`, `(scxml/event t \"close\")`, `(scxml/cond t q)`,
   `(scxml/target t s)`, `(scxml/location a r)`, `(scxml/expr a v)`,
   `(scxml/datamodel M \"datalog\")`).

   A machine is the lifecycle of a NODE: it is bound to the nodes it governs
   with SHACL's own terms (`vocab.sh`), as a property shape is. `(sh/targetClass
   M C)` says it applies to every SHACL instance of class `C` (a node typed
   `rdf/type` `C` or a subclass of it, `rdfs/subClassOf` and the calculated
   dotted rule, `kimun.kernel.graph.hierarchy`), and `(sh/path M r)` names the
   property `r` of the node that holds its current state. The node's state is
   the object of its single standing `(r node s)` (not replaced by another,
   principle 7), and a transition answers the mutations of the node's
   properties: the state property and the `<assign>`s. Its states are terms,
   usually the SKOS concepts of a scheme. Nothing here writes: answers say what
   to write.

   The parts of SCXML that are taken, and how:
   - `final` is sldb's `terminal`: a final state takes no transition;
   - `cond` is a Datalog query written as an EDN string, the kimun condition
     convention of `def-hook` `:when` (`kimun.kernel.action.hooks`): it holds
     when it answers something, and with `:in $ ?subject` it receives the
     subject's term name. The only datamodel is `\"datalog\"` (or none);
   - `event` is a list of SCXML event descriptors (§3.12.1): a descriptor
     matches an event that is it or starts with it plus `.`; `*` matches any.
     A transition without `event` is eventless and is taken only without one;
   - among the enabled transitions of a state the first in document order is
     taken (§3.13); a transition without `target` leaves the state as it is;
   - `<assign location expr>` is sldb's `sets`: `location` is the relation the
     transition writes on the subject and its `expr` values the value (one, or
     a vector when several); a `{relation}` inside a string value is filled with
     the subject's single scalar of that relation, and when it cannot be the
     transition does not hold (sldb `effects_of`);
   - `on_delete` is the transition on the event `retract-event`, raised when
     the subject is retracted, and it must close: its target is a final state;
   - undo never deletes: either an inverse transition is declared, or the
     state proposition is replaced (`:replaces`) by one that restores the state
     the replaced one had replaced (`undo`, `check-change`).

   Out of scope: <parallel>, <history>, compound states, <onentry>/<onexit>,
   executable content other than <assign>, and <script>, <invoke> and <send>."
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [kimun.action.interface.hooks :as hooks]
            [kimun.base.interface.err :as err]
            [kimun.graph.interface.hierarchy :as hierarchy]
            [kimun.query.interface.datalog :as datalog]
            [kimun.support.interface.support :as support]))

(def scxml-iri
  "The namespace of the SCXML terms, `vocab.scxml` (W3C SCXML 1.0, 2015-09-01)."
  "http://www.w3.org/2005/07/scxml#")

(def retract-event
  "The event a retraction of the subject raises: its transition is `on_delete`."
  "retract")

(def datamodels
  "The values of `scxml/datamodel` the evaluator understands (none means Datalog)."
  #{"datalog"})

(def ^:private rdf-type "vocab.rdf/type")
(def ^:private root-class "vocab.scxml/scxml")

(def target-class-relation
  "The relation that binds a machine to the class of the nodes it governs
   (SHACL `sh:targetClass`)."
  "vocab.sh/targetClass")

(def path-relation
  "The relation that names the node property holding the state (SHACL `sh:path`)."
  "vocab.sh/path")

(defn- rel
  "The relation name of SCXML term `local`."
  [local]
  (str "vocab.scxml/" local))

(defn- term-of [node] (when (and (map? node) (contains? node :term)) (:term node)))

(defn standing
  "The propositions of `db` that no proposition `:replaces` (principle 7), in
   document order."
  [db]
  (let [props (:propositions db)
        replaced (support/replaced-ids props)]
    (filterv #(not (contains? replaced (:id %))) props)))

(defn- index-by-r-a
  "`{[r a-term] [prop…]}` of `props`, in their order."
  [props]
  (reduce (fn [m p]
            (if-let [a (term-of (:a p))]
              (update m [(:r p) a] (fnil conj []) p)
              m))
          {} props))

(defn- objects
  "The objects of the propositions `(r a …)` in `idx`, in order."
  [idx r a]
  (mapv :b (get idx [(rel r) a])))

(defn- object-terms
  "The term names of `(objects idx r a)`."
  [idx r a]
  (into [] (keep term-of) (objects idx r a)))

(defn- binding-terms
  "The term names of the objects of `(r m …)` in `idx`, `r` a full relation name."
  [idx r m]
  (into [] (keep (comp term-of :b)) (get idx [r m])))

(defn- event-tokens
  "The event descriptors written on a transition: its `event` strings split on
   whitespace."
  [values]
  (into [] (comp (filter string?) (mapcat #(str/split (str/trim %) #"\s+")) (remove str/blank?)) values))

(defn- read-assign
  "`{:id a :location [rel…] :expr [v…]}` of assign term `a`."
  [idx a]
  {:id a
   :location (object-terms idx "location" a)
   :expr (objects idx "expr" a)})

(defn- read-transition
  "The map of transition term `t` leaving state `source`."
  [idx source t]
  {:id t
   :source source
   :event (event-tokens (objects idx "event" t))
   :conds (filterv string? (objects idx "cond" t))
   :targets (object-terms idx "target" t)
   :assign (mapv #(read-assign idx %) (object-terms idx "assign" t))})

(defn machine-ids
  "The sorted names of the terms of `db` typed `vocab.scxml/scxml`."
  [db]
  (->> (:propositions db)
       (keep #(when (and (= rdf-type (:r %)) (= root-class (term-of (:b %))))
                (term-of (:a %))))
       distinct sort vec))

(defn- read-machine
  "The machine `id` read from the index `idx` of the standing propositions."
  [idx id]
  (let [states (object-terms idx "state" id)
        finals (object-terms idx "final" id)]
    {:id id
     :target-class (binding-terms idx target-class-relation id)
     :path (binding-terms idx path-relation id)
     :initial (object-terms idx "initial" id)
     :datamodel (filterv string? (objects idx "datamodel" id))
     :states states
     :finals finals
     :transitions (vec (for [s (distinct (concat states finals))
                             t (object-terms idx "transition" s)]
                         (read-transition idx s t)))}))

(defn machine
  "The state machine `id` of `db` as data: `{:id :target-class [C…] :path [r…]
   :initial [s…] :datamodel [s…] :states [s…] :finals [s…] :transitions [{:id :source :event [d…] :conds
   [q…] :targets [s…] :assign [{:id :location [r…] :expr [v…]}]}]}`, every
   list in document order (vectors because SCXML allows one value where the
   graph may hold several: `check-machine` says when). Nil when `id` is not
   typed `vocab.scxml/scxml`. Only standing propositions count."
  [db id]
  (when (some #{id} (machine-ids db))
    (read-machine (index-by-r-a (standing db)) id)))

(defn machines
  "Every state machine of `db` (`machine`), sorted by id."
  [db]
  (let [idx (index-by-r-a (standing db))]
    (mapv #(read-machine idx %) (machine-ids db))))

(defn- read-cond
  "The Datalog query of `cond` string `s`: `{:query q}` or `{:error msg}`."
  [s]
  (try
    (let [q (edn/read-string s)]
      (if (or (vector? q) (map? q))
        {:query q}
        {:error (str "cond is not a Datalog query (a vector or a map): " (pr-str s))}))
    (catch #?(:clj Exception :cljs :default) e
      {:error (str "cond does not read as EDN: " (ex-message e))})))

(defn- finding
  "A finding of machine `m`."
  [m code message & [extra]]
  (merge {:code code :machine (:id m) :message message} extra))

(defn- machine-findings
  "The structural findings of machine `m`."
  [m]
  (let [states (set (:states m))
        finals (set (:finals m))
        all-states (into states finals)]
    (concat
     (case (count (:target-class m))
       1 nil
       0 [(finding m :scxml/no-target-class
                   (str "machine " (:id m) " is bound to no class: declare (sh/targetClass " (:id m) " C)"))]
       [(finding m :scxml/many-target-classes (str "machine " (:id m) " declares several target classes")
                 {:classes (:target-class m)})])
     (case (count (:path m))
       1 nil
       0 [(finding m :scxml/no-path
                   (str "machine " (:id m) " names no state property: declare (sh/path " (:id m) " r)"))]
       [(finding m :scxml/many-paths (str "machine " (:id m) " declares several state properties")
                 {:paths (:path m)})])
     (when (and (empty? states) (empty? finals))
       [(finding m :scxml/no-states (str "machine " (:id m) " declares no state"))])
     (case (count (:initial m))
       1 (when-not (contains? all-states (first (:initial m)))
           [(finding m :scxml/initial-not-a-state
                     (str "initial " (first (:initial m)) " is not a state of " (:id m))
                     {:state (first (:initial m))})])
       0 [(finding m :scxml/no-initial (str "machine " (:id m) " declares no initial state"))]
       [(finding m :scxml/many-initial (str "machine " (:id m) " declares several initial states")
                 {:states (:initial m)})])
     (when (> (count (:datamodel m)) 1)
       [(finding m :scxml/many-datamodels (str "machine " (:id m) " declares several datamodels"))])
     (for [dm (:datamodel m) :when (not (contains? datamodels dm))]
       (finding m :scxml/unsupported-datamodel
                (str "datamodel " (pr-str dm) " is not supported (only " (str/join ", " (sort datamodels)) ")")
                {:datamodel dm}))
     (for [s (sort (filter states finals))]
       (finding m :scxml/state-and-final (str s " is both a state and a final state") {:state s}))
     (mapcat
      (fn [t]
        (let [tf (fn [code msg & [extra]] (finding m code msg (merge {:transition (:id t) :source (:source t)} extra)))]
          (concat
           (when (contains? finals (:source t))
             [(tf :scxml/final-has-transition
                  (str "final state " (:source t) " has transition " (:id t) ": a final state takes no transition"))])
           (when (> (count (:targets t)) 1)
             [(tf :scxml/many-targets (str "transition " (:id t) " has several targets") {:targets (:targets t)})])
           (for [g (:targets t) :when (not (contains? all-states g))]
             (tf :scxml/unknown-target (str "target " g " of " (:id t) " is not a state of " (:id m)) {:target g}))
           (when (> (count (:conds t)) 1)
             [(tf :scxml/many-conds (str "transition " (:id t) " has several conds"))])
           (for [c (:conds t) :let [{:keys [error]} (read-cond c)] :when error]
             (tf :scxml/bad-cond error {:cond c}))
           (when (and (some #{retract-event} (:event t))
                      (not (and (= 1 (count (:targets t))) (contains? finals (first (:targets t))))))
             [(tf :scxml/retract-not-closing
                  (str "transition " (:id t) " on " (pr-str retract-event) " (on_delete) must target a final state"))])
           (mapcat (fn [a]
                     (concat
                      (when-not (= 1 (count (:location a)))
                        [(tf :scxml/assign-location
                             (str "assign " (:id a) " of " (:id t) " needs exactly one location (a relation)")
                             {:assign (:id a)})])
                      (when (empty? (:expr a))
                        [(tf :scxml/assign-without-expr
                             (str "assign " (:id a) " of " (:id t) " has no expr") {:assign (:id a)})])))
                   (:assign t)))))
      (:transitions m)))))

(defn check-machine
  "The structural findings of machine `m` (a `machine` map): the binding to
   its nodes, exactly one `sh/targetClass` and one `sh/path`; exactly one
   initial state that is a state; final states with no transition (sldb
   `terminal`); one target per transition, a state of the machine; at most one
   `cond`, readable as a Datalog query; a supported datamodel; one location
   and some expr per assign; the `retract-event` transition (`on_delete`)
   closing on a final state. `[{:code :scxml/… :machine :message …}]`, empty
   when the machine is sound."
  [m]
  (vec (machine-findings m)))

(defn check-machines
  "`check-machine` over every machine of `db`, plus `:scxml/shared-state` for a
   state two machines declare (its transitions would be both machines') and
   `:scxml/shared-binding` for two machines bound to the same class and state
   property (a node would have two lifecycles on one property)."
  [db]
  (let [ms (machines db)
        owners (reduce (fn [acc m]
                         (reduce #(update %1 %2 (fnil conj []) (:id m))
                                 acc (distinct (concat (:states m) (:finals m)))))
                       {} ms)
        bound (group-by (juxt (comp first :target-class) (comp first :path))
                        (filter #(and (= 1 (count (:target-class %))) (= 1 (count (:path %)))) ms))]
    (vec (concat (mapcat check-machine ms)
                 (for [[s ids] (sort-by key owners) :when (> (count ids) 1)]
                   {:code :scxml/shared-state :machine (first ids) :machines ids :state s
                    :message (str "state " s " belongs to machines " (str/join ", " ids))})
                 (for [[[c r] same] (sort-by key bound) :when (> (count same) 1)
                       :let [ids (mapv :id same)]]
                   {:code :scxml/shared-binding :machine (first ids) :machines ids :class c :path r
                    :message (str "machines " (str/join ", " ids) " are all bound to " c " by " r)})))))

(defn- as-machine
  "Machine map of `machine` (an id or a `machine` map) in `db`; raises
   `:scxml/unknown-machine` when there is none."
  [db machine-or-id]
  (or (if (map? machine-or-id) machine-or-id (machine db machine-or-id))
      (err/raise :scxml/unknown-machine (str "no state machine " (pr-str machine-or-id))
                 {:machine machine-or-id})))

(defn- bound-path
  "The state property of machine `m` (its single `sh/path`), or nil."
  [m]
  (when (= 1 (count (:path m))) (first (:path m))))

(defn- bound-class
  "The class of the nodes machine `m` governs (its single `sh/targetClass`), or nil."
  [m]
  (when (= 1 (count (:target-class m))) (first (:target-class m))))

(defn- types-of
  "`{node #{class…}}` of the standing `(rdf/type node class)` among `props`."
  [props]
  (reduce (fn [acc p]
            (let [a (term-of (:a p)) b (term-of (:b p))]
              (if (and (= rdf-type (:r p)) a b) (update acc a (fnil conj #{}) b) acc)))
          {} props))

(defn- target-of?
  "Whether `node` is a SHACL instance of the class of machine `m`: typed that
   class or one of its subclasses (`hierarchy/descends?` over `hidx`), by the
   `{node #{class}}` `types`."
  [types hidx m node]
  (when-let [c (bound-class m)]
    (boolean (some #(hierarchy/descends? hidx c false %) (get types node)))))

(defn targets?
  "Whether the node named `node` is governed by machine `m` (an id or a
   `machine` map) of `db`: a SHACL instance of its `sh/targetClass`."
  [db m node]
  (let [m (if (map? m) m (machine db m))
        props (standing db)]
    (boolean (and m (target-of? (types-of props) (hierarchy/index props) m node)))))

(defn- state-props
  "The standing propositions `(path node …)` of the state property of `m`."
  [props m node]
  (let [r (bound-path m)]
    (filterv #(and r (= r (:r %)) (= node (term-of (:a %)))) props)))

(defn- state-of
  "The state of `node` in `m` among the standing `props`, `types` and `hidx`
   (see `current-state`)."
  [props types hidx m node]
  (cond
    (not (and (bound-class m) (bound-path m))) {:unbound true}
    (not (target-of? types hidx m node)) {:not-target true}
    :else
    (let [ps (state-props props m node)
          states (into (set (:states m)) (:finals m))]
      (case (count ps)
        0 {:none true}
        1 (let [v (term-of (:b (first ps)))]
            (if (contains? states v)
              {:state v :proposition (first ps)}
              {:not-a-state (:b (first ps)) :proposition (first ps)}))
        {:ambiguous ps}))))

(defn current-state
  "The state of `node` (a term name) in machine `m` of `db`: what its state
   property (the machine's `sh/path`) holds. `{:state s :proposition p}` for
   its single standing value when it is a state of `m`; `{:none true}` when the
   node has no value; `{:ambiguous [p…]}` when it has several;
   `{:not-a-state v :proposition p}` when its value is not a state of `m`;
   `{:not-target true}` when the node is not an instance of the machine's
   `sh/targetClass`; `{:unbound true}` when `m` lacks a single binding."
  [db m node]
  (let [m (as-machine db m)
        props (standing db)]
    (state-of props (types-of props) (hierarchy/index props) m node)))

(defn- descriptor-matches?
  "SCXML §3.12.1: descriptor `d` matches event name `e` when it is `*`, equal to
   `e`, or a prefix of `e` by whole dot-separated tokens (`.*` and a trailing
   `.` ignored)."
  [d e]
  (let [d (-> d (str/replace #"\.\*$" "") (str/replace #"\.$" ""))]
    (or (= "*" d) (= d e) (str/starts-with? e (str d ".")))))

(defn- event-enables?
  "Whether transition `t` is enabled by `event`: eventless transitions only
   without an event, the others when one of their descriptors matches it."
  [t event]
  (if (nil? event)
    (empty? (:event t))
    (boolean (some #(descriptor-matches? % event) (:event t)))))

(defn- cond-holds
  "`:holds`, `:false` or `{:error msg}` of the conds of `t` over `db` for `subject`."
  [db t subject]
  (if-let [c (first (:conds t))]
    (let [{:keys [query error]} (read-cond c)]
      (if error
        {:error error}
        (try
          (let [res (if (hooks/takes-subject? query)
                      (datalog/datalog-q db query subject)
                      (datalog/datalog-q db query))]
            (if (or (nil? res) (and (coll? res) (empty? res))) :false :holds))
          (catch #?(:clj Exception :cljs :default) e
            {:error (str "cond failed: " (ex-message e))}))))
    :holds))

(defn- scalar-text
  "The text a scalar literal fills a `{relation}` with, or nil when `v` is not a
   string, number or boolean."
  [v]
  (cond
    (string? v) v
    (or (number? v) (boolean? v)) (str v)
    :else nil))

(def ^:private placeholder #"\{([A-Za-z_][A-Za-z0-9_./\-]*)\}")

(defn- fill
  "Value `v` of an expr with each `{relation}` of a string filled from
   `subject`'s single standing scalar of that relation in `idx`; `{:unfilled
   relation}` when one cannot be."
  [idx subject v]
  (if-not (string? v)
    v
    (let [missing (volatile! nil)
          out (str/replace v placeholder
                           (fn [[whole r]]
                             (let [vals (mapv :b (get idx [r subject]))
                                   txt (when (= 1 (count vals)) (scalar-text (first vals)))]
                               (or txt (do (vreset! missing r) whole)))))]
      (if-let [r @missing] {:unfilled r} out))))

(defn- sets-of
  "sldb's `sets` of transition `t` for `subject`: `{relation value-or-vector}`,
   or `{:unfilled relation}`."
  [idx subject t]
  (reduce (fn [acc a]
            (let [vals (mapv #(fill idx subject %) (:expr a))]
              (if-let [u (some #(when (and (map? %) (:unfilled %)) %) vals)]
                (reduced u)
                (assoc acc (first (:location a)) (if (= 1 (count vals)) (first vals) vals)))))
          {} (:assign t)))

(defn- mutations-of
  "The mutations of `subject`'s properties a transition from the state
   proposition `prop` to `target` makes, with `sets` its assigns: one
   `{:property r :node subject :values [b…] :replaces [id…]}` per property,
   `:values` its new values (graph endpoints: `{:term s}` or a literal) and
   `:replaces` the ids of the standing propositions `(r subject …)` they replace
   (append-only, principle 7). The state property comes first, and only when the
   state changes; then the assigns in document order."
  [idx subject prop from target sets assign-order]
  (let [old-ids (fn [r] (mapv :id (get idx [r subject])))]
    (vec (concat
          (when (not= from target)
            [{:property (:r prop) :node subject :values [{:term target}] :replaces [(:id prop)]}])
          (for [r (distinct assign-order)
                :let [v (get sets r)]]
            {:property r :node subject :values (if (vector? v) v [v]) :replaces (old-ids r)})))))

(defn transition
  "Evaluates, without writing, `event` (a string; nil for eventless
   transitions) on `subject` (a term name) in `machine` (an id or a `machine`
   map) of `db`. The subject is in the state of its single standing state
   proposition; the first transition of that state in document order whose
   event matches, whose `cond` holds and whose `{relation}` values fill is
   taken.

   Allowed: `{:allowed? true :machine :subject :event :from :transition
   :target :final? :state-relation :replaces :sets :mutations}`: `:target` is
   the new state (`:from` for a targetless transition), `:final?` whether it
   is final, `:state-relation` the node property that holds the state (the
   machine's `sh/path`) and `:replaces` the id of the proposition the new
   state must replace (append-only), `:sets` the `{relation value}` the
   transition assigns (sldb `sets`), and `:mutations` the changes of the
   node's properties (`mutations-of`): the state property, when the state
   changes, and each assigned property.

   Not allowed: `{:allowed? false :reason r …}`, `r` one of `:unbound` (the
   machine lacks its `sh/targetClass` or `sh/path`), `:not-target` (the node is
   not an instance of the target class), `:not-a-state` (the state property
   holds a value that is not a state of the machine), `:no-state`,
   `:ambiguous-state`, `:final` (a final state takes no transition, sldb
   `terminal`), `:no-transition` (none matches the event) or `:blocked` (each
   matching one failed; `:blocked` lists `{:transition :why}`, `:why` one of
   `:cond-false`, `{:cond-error msg}` or `{:unfilled relation}`)."
  [db machine subject event]
  (let [m (as-machine db machine)
        base {:machine (:id m) :subject subject :event event}
        cur (current-state db m subject)]
    (cond
      (:unbound cur) (assoc base :allowed? false :reason :unbound)
      (:not-target cur) (assoc base :allowed? false :reason :not-target)
      (contains? cur :not-a-state) (assoc base :allowed? false :reason :not-a-state :value (:not-a-state cur))
      (:none cur) (assoc base :allowed? false :reason :no-state)
      (:ambiguous cur) (assoc base :allowed? false :reason :ambiguous-state
                              :states (mapv (comp term-of :b) (:ambiguous cur)))
      :else
      (let [from (:state cur)
            prop (:proposition cur)
            base (assoc base :from from)]
        (if (some #{from} (:finals m))
          (assoc base :allowed? false :reason :final)
          (let [cands (filterv #(and (= from (:source %)) (event-enables? % event)) (:transitions m))
                idx (index-by-r-a (standing db))]
            (if (empty? cands)
              (assoc base :allowed? false :reason :no-transition)
              (loop [[t & more] cands blocked []]
                (if (nil? t)
                  (assoc base :allowed? false :reason :blocked :blocked blocked)
                  (let [c (cond-holds db t subject)
                        sets (when (= :holds c) (sets-of idx subject t))]
                    (cond
                      (map? c) (recur more (conj blocked {:transition (:id t) :why {:cond-error (:error c)}}))
                      (= :false c) (recur more (conj blocked {:transition (:id t) :why :cond-false}))
                      (:unfilled sets) (recur more (conj blocked {:transition (:id t) :why sets}))
                      :else
                      (let [target (or (first (:targets t)) from)]
                        (assoc base :allowed? true
                               :transition (:id t)
                               :target target
                               :final? (boolean (some #{target} (:finals m)))
                               :state-relation (:r prop)
                               :replaces (:id prop)
                               :sets sets
                               :mutations (mutations-of idx subject prop from target sets
                                                        (map (comp first :location) (:assign t))))))))))))))))

(defn on-retract
  "`transition` on `retract-event`: what the retraction of `subject` closes it
   with (sldb `on_delete`)."
  [db machine subject]
  (transition db machine subject retract-event))

(defn- prop-by-id
  "The proposition of `db` with `:id` `id`, or nil."
  [db id]
  (some #(when (= id (:id %)) %) (:propositions db)))

(defn- not-in-state
  "The `:reason` (and extra keys) of a `current-state` answer `cur` that names
   no state, or nil when it names one."
  [cur]
  (cond
    (:unbound cur) {:reason :unbound}
    (:not-target cur) {:reason :not-target}
    (contains? cur :not-a-state) {:reason :not-a-state :value (:not-a-state cur)}
    (:none cur) {:reason :no-state}
    (:ambiguous cur) {:reason :ambiguous-state}
    :else nil))

(defn undo
  "How to undo the last state change of `subject` in `machine` without
   deleting history: `{:allowed? true :target s :replaces id :state-relation r}`
   says to write `(r subject s)` replacing the current state proposition `id`,
   `s` being the state that proposition had replaced. `{:allowed? false
   :reason r}` with `r` `:unbound`, `:not-target`, `:not-a-state`,
   `:no-state`, `:ambiguous-state` (as in `transition`) or `:nothing-to-undo`
   (the current state replaced no other state of the machine; an inverse
   transition, if declared, is taken with `transition`). Propositions are
   content-addressed: written again in the same context, `(r subject s)` is the
   proposition it once was and only adds to its `:also-at`, so the restoring
   one must be told apart (another context, today)."
  [db machine subject]
  (let [m (as-machine db machine)
        base {:machine (:id m) :subject subject}
        cur (current-state db m subject)
        states (into (set (:states m)) (:finals m))]
    (if-let [no (not-in-state cur)]
      (merge base {:allowed? false} no)
      (let [p (:proposition cur)
            prev (some->> (support/latest-replaces p) (prop-by-id db))]
        (if (and prev (= (:r prev) (:r p)) (= (:a prev) (:a p)) (contains? states (term-of (:b prev))))
          (assoc base :allowed? true :from (:state cur) :target (term-of (:b prev))
                 :replaces (:id p) :state-relation (:r p))
          (assoc base :allowed? false :reason :nothing-to-undo :from (:state cur)))))))

(defn- change-ctx
  "What `check-change` reads of `db`, computed once: its machines, the standing
   propositions, the types of every node and the class hierarchy."
  [db]
  (let [props (standing db)]
    {:db db :machines (machines db) :props props
     :types (types-of props) :hidx (hierarchy/index props)}))

(defn- governing
  "The machines of `ctx` whose state property is relation `r` and whose target
   class has `node` as an instance."
  [{:keys [machines types hidx]} r node]
  (filterv #(and (= r (bound-path %)) (target-of? types hidx % node)) machines))

(defn- check-change*
  "`check-change` of `new` over `ctx` (`change-ctx`)."
  [{:keys [db] :as ctx} new]
  (let [old (some->> (support/latest-replaces new) (prop-by-id db))
        node (term-of (:a new))
        m (when (and old node (= (:r old) (:r new)) (= (:a old) (:a new)))
            (first (governing ctx (:r new) node)))]
    (when m
      (let [from (some-> old :b term-of)
            to (term-of (:b new))
            base {:machine (:id m) :proposition (:id new) :replaces (:id old) :from from :to to}
            states (set (concat (:states m) (:finals m)))
            before (some->> (support/latest-replaces old) (prop-by-id db))]
        (cond
          (not (and (contains? states from) (contains? states to)))
          (assoc base :valid? false :reason :not-a-state)

          (and before (= (:r before) (:r old)) (= (:a before) (:a old)) (= to (term-of (:b before))))
          (assoc base :valid? true :kind :undo)

          (some #{from} (:finals m))
          (assoc base :valid? false :reason :final)

          :else
          (let [ts (filterv #(and (= from (:source %)) (= to (or (first (:targets %)) from))) (:transitions m))]
            (if (seq ts)
              (assoc base :valid? true :kind :transition :transitions (mapv :id ts))
              (assoc base :valid? false :reason :no-transition))))))))

(defn check-change
  "Whether proposition `new` of `db`, which `:replaces` the proposition `old`
   of the same relation and subject, is a valid change of state. It is one
   when its relation is the state property (`sh/path`) of a machine whose
   `sh/targetClass` has its subject as an instance; nil otherwise.
   Valid: `{:valid? true :kind :transition :transitions [t…]}` when the
   machine declares a transition from the old state to the new one (its event
   and cond are not evaluated: they belong to the moment it is taken), or
   `{:valid? true :kind :undo}` when `new` restores the state `old` had
   replaced (undo by `:replaces`, history kept). Otherwise `{:valid? false
   :reason r}`, `r` one of `:final` (the old state is final, sldb `terminal`),
   `:not-a-state` (the old or the new value is not a state of the machine) or
   `:no-transition`."
  [db new]
  (check-change* (change-ctx db) new))

(defn check-changes
  "Every invalid change of state in `db`: `check-change` of each proposition
   that `:replaces` another, kept when not valid, plus
   `{:valid? false :reason :ambiguous-state}` for a node with several standing
   values of a machine's state property."
  [db]
  (let [{:keys [machines props types hidx] :as ctx} (change-ctx db)
        bad (for [p (:propositions db)
                  :when (:replaces p)
                  :let [c (check-change* ctx p)]
                  :when (and c (not (:valid? c)))]
              c)
        amb (for [m machines
                  :let [r (bound-path m)
                        by-subject (group-by (comp term-of :a)
                                             (filter #(and r (= r (:r %)) (term-of (:a %))
                                                           (target-of? types hidx m (term-of (:a %))))
                                                     props))]
                  [subject ps] (sort-by key by-subject)
                  :when (> (count ps) 1)]
              {:machine (:id m) :subject subject :valid? false :reason :ambiguous-state
               :states (mapv (comp term-of :b) ps) :propositions (mapv :id ps)})]
    (vec (concat bad amb))))
