(ns kimun.action.rules
  "Declarative closed `(mutation × class) -> action` rule table and canonical
   idempotency seal calculator for Kimun's resident mutation detector (Point 10).

   Closed mutation kinds:
   - `:anchor-changed` (`:moved` / `:loose` anchors)
   - `:doc-edited` (modified Markdown / projection file)
   - `:file-changed` (added, deleted, or renamed project file)
   - `:contract-changed` (schema, shape, projection, or declaration change)
   - `:declaration-broken` (broken `.clj` declaration or missing include)

   Closed action set (anything requiring custom logic belongs in `def-hook`):
   - `:reindex`
   - `:propose`
   - `:accept`
   - `:revalidate`
   - `:regenerate`
   - `:needs-human`"
  (:require [clojure.string :as str]
            [kimun.base.interface.canon :as canon]
            [kimun.base.interface.err :as err]
            [kimun.ports.interface.default :as default-host]))

(def mutation-kinds
  "Closed set of mutation event keywords supported by declarative rules."
  #{:anchor-changed :doc-edited :file-changed :contract-changed :declaration-broken})

(def closed-actions
  "Closed set of action keywords supported by declarative rules."
  #{:reindex :propose :accept :revalidate :regenerate :needs-human})

(defn check-rule
  "Validates and normalizes a declarative mutation rule `{:name :mutation
   :class :action}`, raising `:action/invalid-rule` on invalid fields."
  [rule]
  (let [bad (fn [msg]
              (err/raise :action/invalid-rule
                         (str "invalid mutation rule: " msg)
                         {:rule rule}))]
    (when-not (map? rule)
      (bad "rule must be a map"))
    (let [rname (:name rule)
          mut (:mutation rule)
          act (:action rule)
          cls (or (:class rule) :*)]
      (when-not (and (or (string? rname) (keyword? rname))
                     (not (str/blank? (name rname))))
        (bad ":name must be a non-blank string or keyword"))
      (when-not (contains? mutation-kinds mut)
        (bad (str ":mutation must be one of " (pr-str (sort mutation-kinds)) ", got " (pr-str mut))))
      (when-not (contains? closed-actions act)
        (bad (str ":action must be one of " (pr-str (sort closed-actions)) ", got " (pr-str act))))
      (when-not (or (= :* cls) (string? cls) (keyword? cls) (symbol? cls))
        (bad (str ":class must be :* or a class name, got " (pr-str cls))))
      (cond-> {:name (if (keyword? rname) (name rname) (str rname))
               :mutation mut
               :class (if (= :* cls) :* (str cls))
               :action act}
        (string? (:doc rule)) (assoc :doc (:doc rule))
        (string? (:transition rule)) (assoc :transition (:transition rule))
        (string? (:machine rule)) (assoc :machine (:machine rule))))))

(defn valid-rule?
  "True when `rule` passes `check-rule` without raising."
  [rule]
  (try
    (boolean (check-rule rule))
    (catch clojure.lang.ExceptionInfo _
      false)))

(defn- class-matches?
  "True when rule class selector `rc` matches event class/classes."
  [rc event]
  (let [ev-classes (into #{}
                         (keep #(when (some? %) (str %)))
                         (concat [(:class event)] (:classes event)))]
    (or (= :* rc)
        (nil? rc)
        (contains? ev-classes (str rc))
        (and (not (str/includes? (str rc) "/"))
             (some #(= (str rc) (last (str/split % #"/" -1))) ev-classes)))))

(defn match-rules
  "Returns normalized rules from `rules` matching `event` sorted by `:name`."
  [rules event]
  (let [mut (:mutation event)]
    (->> (map check-rule rules)
         (filter (fn [r]
                   (and (= mut (:mutation r))
                        (class-matches? (:class r) event))))
         (sort-by :name)
         vec)))

(defn idempotency-key
  "Canonical SHA-256 seal key preventing `rule` from firing twice on the same
   `event` and state hash."
  [host rule event state-hash]
  (canon/digest (or host default-host/host)
                {:rule (:name rule)
                 :mutation (:mutation event)
                 :action (:action rule)
                 :subject (str (or (:subject event) (:path event) ""))
                 :state-hash (str (or state-hash (:state-hash event) (:blob event) ""))}))

(defn plan-actions
  "Matches `rules` against `events`, computes canonical idempotency keys, filters
   out any already present in `seen-seals`, and returns `{:actions [...]
   :skipped-seals [...] :new-seals #{...}}`."
  [host rules events seen-seals]
  (let [seen (set (or seen-seals #{}))
        norm-rules (mapv check-rule rules)]
    (reduce (fn [acc event]
              (let [matched (match-rules norm-rules event)]
                (reduce (fn [a r]
                          (let [skey (idempotency-key host r event (:state-hash event))]
                            (if (contains? seen skey)
                              (update a :skipped-seals conj skey)
                              (-> a
                                  (update :actions conj {:seal skey
                                                         :rule (:name r)
                                                         :mutation (:mutation r)
                                                         :action (:action r)
                                                         :class (:class r)
                                                         :transition (:transition r)
                                                         :machine (:machine r)
                                                         :event event})
                                  (update :new-seals conj skey)))))
                        acc
                        matched)))
            {:actions [] :skipped-seals [] :new-seals #{}}
            events)))
