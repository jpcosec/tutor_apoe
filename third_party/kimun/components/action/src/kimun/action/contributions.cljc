(ns kimun.action.contributions
  "What models contribute and what was decided about it (docs/v2/drafts/
   decisiones-pendientes.md, «Respuestas con los principios del dueño», 9): a
   model (a System One, an LLM) is an author with a version, a `:why` and a
   probability; a policy declared as a `:decide` hook
   (`kimun.kernel.action.hooks/decide`) decides whether a contribution is
   accepted alone, waits as a proposal or is discarded; and every decision, of
   the policy or of a person (accept, dismiss, replace), is an event of the
   contribution log, the learning data.

   This namespace is pure: it checks a contribution, builds events, renders and
   reads the log text (`kimun/contributions.edn`, written by `kimun.ops.sdk`)
   and answers which proposals are pending. The log is a vector of events in the
   order they arrived, one per line with sorted keys:
   `{:event :proposed|:auto-accepted|:auto-discarded|:accepted|:dismissed|:replaced
     :id :r :a :b :context :by :why :probability :author-kind :at :decided-by
     :reason :replacement}`, never a nil value. A proposal is pending when a
   `:proposed` event has no later `:accepted`, `:dismissed` or `:replaced` of the
   same `:id`; it keeps the author of its first `:proposed` event."
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.graph.interface.db :as db]
            [kimun.graph.interface.types :as types]))

(def contribution-keys
  "The keys of a contribution: `:r :a :b` the proposition, `:by` the model and
   its version (`\"<model> <version>\"`), `:why` its reason and, optionally,
   `:probability` in [0, 1]."
  #{:r :a :b :by :why :probability})

(def event-kinds
  "The kinds of event of the log: what a model or a hook proposed, what the
   policy accepted or discarded alone, and what a person accepted, dismissed or
   replaced."
  #{:proposed :auto-accepted :auto-discarded :accepted :dismissed :replaced})

(def closing-events
  "The events that close a pending proposal: a person decided."
  #{:accepted :dismissed :replaced})

(defn- bad
  "Raises `:action/bad-contribution` about `field` of contribution `c`."
  [field msg c]
  (err/raise :action/bad-contribution (str "bad contribution, " (pr-str field) ": " msg)
             {:field field :contribution (pr-str c)}))

(defn relation-of
  "The qualified name of the declared relation `r` (a string, symbol or keyword)
   in `db`: its exact name among `kimun.kernel.graph.db/relations` (vocabularies
   loaded included), else the one relation whose bare name it is. Anything else
   is `:action/bad-result` with `:field :r`: a model may only use declared
   relations."
  [db r]
  (let [s (cond (string? r) r (symbol? r) (str r) (keyword? r) (subs (str r) 1) :else nil)
        rels (db/relations db)
        by-name (when s (filterv #(= s (:name %)) (vals rels)))]
    (cond
      (and s (contains? rels s)) s
      (= 1 (count by-name)) (:relation (first by-name))
      :else (err/raise :action/bad-result
                       (str "a contribution uses a relation that is not declared: " (pr-str r)
                            (when (> (count by-name) 1)
                              (str " (ambiguous: " (str/join ", " (sort (map :relation by-name))) ")")))
                       {:field :r :relation (pr-str r)}))))

(defn- node
  "The tagged node of endpoint `v` (`field` `:a` or `:b` of contribution `c`): a
   symbol is a term."
  [field v c]
  (let [n (if (symbol? v) {:term (str v)} v)]
    (when (= :unknown (types/node-kind n))
      (bad field (str "a node is a term (symbol), a scalar or a tagged node, got " (pr-str v)) c))
    n))

(defn check-proposition
  "The proposition `{:r :a :b}` `m` checked against `db`: `:r` the qualified
   declared relation (`relation-of`), `:a`/`:b` tagged nodes; a missing or bad
   endpoint is `:action/bad-contribution` with the `:field`."
  [db m]
  (when-not (map? m)
    (bad :proposition (str "a proposition is a map {:r :a :b}, got " (pr-str m)) m))
  (doseq [k [:r :a :b]]
    (when (nil? (get m k)) (bad k "is missing" m)))
  {:r (relation-of db (:r m))
   :a (node :a (:a m) m)
   :b (node :b (:b m) m)})

(defn check
  "The contribution `c` checked and normalized against `db`: `{:r :a :b :by :why
   :probability?}` with `:r` the qualified declared relation and `:a`/`:b`
   tagged nodes; `:probability` is absent when `c` has none (never nil nor an
   invented value). `:by` must be a non-blank string with a space (`\"<model>
   <version>\"`), `:why` a non-blank string and `:probability` a number in [0,
   1]; anything else is `:action/bad-contribution` with the `:field`. A relation
   that is not declared is `:action/bad-result` (`relation-of`)."
  [db c]
  (when-not (map? c)
    (bad :contribution (str "a contribution is a map {:r :a :b :by :why :probability}, got " (pr-str c)) c))
  (when-let [extra (seq (remove contribution-keys (keys c)))]
    (bad (first (sort extra)) (str "unknown keys " (pr-str (vec (sort extra)))) c))
  (doseq [k [:r :a :b :by :why]]
    (when (nil? (get c k)) (bad k "is missing" c)))
  (let [{:keys [by why probability]} c]
    (when-not (and (string? by) (not (str/blank? by)) (str/includes? (str/trim by) " "))
      (bad :by (str "the author of a contribution is \"<model> <version>\", got " (pr-str by)) c))
    (when-not (and (string? why) (not (str/blank? why)))
      (bad :why (str "a contribution says why: a non-blank string, got " (pr-str why)) c))
    (when (and (contains? c :probability)
               (not (and (number? probability) (<= 0 probability 1))))
      (bad :probability (str "a probability is a number in [0, 1], got " (pr-str probability)) c))
    (cond-> (assoc (check-proposition db (select-keys c [:r :a :b]))
                   :by (str/trim by)
                   :why why)
      (some? probability) (assoc :probability probability))))

(defn event
  "The log event `kind` (one of `event-kinds`) made of the map `m`, without its
   nil values and keys outside the event shape."
  [kind m]
  (into {:event kind}
        (filter (comp some? val))
        (select-keys m [:id :r :a :b :context :by :why :probability :author-kind :at
                        :decided-by :reason :replacement])))

(defn- sorted
  "`x` with every map, at any depth, as a map sorted by key: one printing."
  [x]
  (cond
    (map? x) (into (sorted-map-by (fn [a b] (compare (str a) (str b))))
                   (map (fn [[k v]] [k (sorted v)])) x)
    (vector? x) (mapv sorted x)
    (seq? x) (map sorted x)
    :else x))

(defn render
  "The text of the log `events`: a vector, one event per line, keys sorted at
   every depth; the same events give the same bytes."
  [events]
  (if (empty? events)
    "[]\n"
    (str "[\n" (apply str (map #(str (pr-str (sorted %)) "\n") events)) "]\n")))

(defn- bad-log
  "Raises `:action/bad-log` for `file` at `line`."
  [file line msg]
  (err/raise :action/bad-log (str file ":" line ": the contribution log does not read: " msg)
             {:file file :line line}))

(defn- first-bad-line
  "The 1-based line of `text` (rendered as `render` renders it) that does not
   read as an event, or nil."
  [text]
  (let [lines (str/split-lines text)]
    (first (keep-indexed
            (fn [i l]
              (let [t (str/trim l)]
                (when-not (or (str/blank? t) (#{"[" "]" "[]"} t)
                              (map? (err/rescue-any (fn [_] nil) (edn/read-string t))))
                  (inc i))))
            lines))))

(defn read-log
  "The events of the log `text` (of `file`, for messages); nil or blank text is
   an empty log. A text that is not a vector of events (maps with an `:event`
   of `event-kinds` and an `:id`) is `:action/bad-log` with the `:line`."
  [text file]
  (if (str/blank? text)
    []
    (let [v (err/rescue-any (fn [e] (bad-log file (or (first-bad-line text) 1) (ex-message e)))
                            (edn/read-string text))]
      (when-not (vector? v)
        (bad-log file 1 (str "it is not a vector of events, got " (pr-str (type v)))))
      (doseq [[i e] (map-indexed vector v)]
        (when-not (and (map? e) (contains? event-kinds (:event e)) (string? (:id e)))
          (bad-log file (or (first-bad-line text) (+ 2 i))
                   (str "event " (inc i) " is not {:event <kind> :id <proposition id> ...}: " (pr-str e)))))
      v)))

(def proposal-keys
  "What a pending proposal shows."
  [:id :r :a :b :context :by :why :probability :author-kind])

(defn pending
  "The pending proposals of the log `events`, in the order they were first
   proposed: each the `proposal-keys` of its first `:proposed` event after the
   last closing event (`closing-events`) of its `:id`."
  [events]
  (let [open (reduce (fn [acc e]
                       (cond
                         (= :proposed (:event e))
                         (if (contains? (:open acc) (:id e))
                           acc
                           (-> acc
                               (assoc-in [:open (:id e)] (select-keys e proposal-keys))
                               (update :order conj (:id e))))

                         (contains? closing-events (:event e))
                         (update acc :open dissoc (:id e))

                         :else acc))
                     {:open {} :order []}
                     events)]
    (vec (distinct (keep #(get-in open [:open %]) (:order open))))))

(defn proposal
  "The pending proposal `id` of the log `events`, else `:action/unknown-proposal`."
  [events id]
  (or (first (filter #(= id (:id %)) (pending events)))
      (err/raise :action/unknown-proposal (str "no pending proposal " (pr-str id)) {:id id})))

(defn for-author
  "The events of the log `events` that concern the author `by`: the ones it made
   and the decisions (of a person or a policy) about what it proposed, in order."
  [events by]
  (let [ids (into #{} (keep #(when (= by (:by %)) (:id %))) events)]
    (filterv #(or (= by (:by %))
                  (and (contains? closing-events (:event %)) (contains? ids (:id %))))
             events)))
