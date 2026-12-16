(ns kimun.models.classes
  "Pure Ring 1 EDN class/mixin primitive for orthogonal compression and reverse
   pattern matching over `(r a b)` triples.

   A class descriptor is plain EDN data:
   `{:name \"Task\" :extends [\"WorkItem\"] :fijas [[\"desk.base/isa\" {:term \"WorkItem\"}] ...]
     :slots [{:key :status :rel \"desk.base/has-status\" :default {:term \"todo\"} :required? true}]}`."
  (:require [clojure.set :as set]
            [clojure.string :as str]
            [kimun.base.interface.err :as err]))

(defn- resolve-order
  "Topologically resolves `:extends` lineage of `class-name` in `registry`,
   ancestors first, raising `:models/invalid` on missing class or cycle."
  [registry class-name]
  (letfn [(visit [[seen order path] nm]
            (when (some #{nm} path)
              (err/raise :models/invalid
                         (str "cycle in :extends for class `" nm "`: " (pr-str (conj path nm)))
                         {:class nm :path (conj path nm)}))
            (when-not (contains? registry nm)
              (err/raise :models/invalid
                         (str "unknown class `" nm "`")
                         {:class nm}))
            (if (contains? seen nm)
              [seen order path]
              (let [cls (get registry nm)
                    [seen' order' _] (reduce visit [seen order (conj path nm)] (:extends cls))]
                [(conj seen' nm) (conj order' nm) path])))]
    (second (visit [#{} [] []] class-name))))

(defn compose-class
  "Composes `class-name` with its transitive `:extends` mixins/superclasses in
   `registry`, deduplicating `:fijas` and merging `:slots` by `:key`."
  [registry class-name]
  (let [order (resolve-order registry class-name)
        fijas (reduce (fn [acc nm]
                        (reduce (fn [xs fija]
                                  (if (some #{fija} xs) xs (conj xs fija)))
                                acc
                                (:fijas (get registry nm))))
                      []
                      order)
        slots-by-key (atom {})
        slot-keys (atom [])]
    (doseq [nm order
            s (:slots (get registry nm))]
      (let [k (:key s)]
        (when-not (contains? @slots-by-key k)
          (swap! slot-keys conj k))
        (swap! slots-by-key update k #(merge (or % {}) s))))
    {:name class-name
     :lineage order
     :fijas fijas
     :slots (mapv @slots-by-key @slot-keys)}))

(defn- normalize-classes
  "Normalizes `class-names` (single name or collection) into a vector of names."
  [class-names]
  (if (coll? class-names)
    (vec (distinct class-names))
    [class-names]))

(defn- fija->triple
  "Expands a `:fijas` entry `[r b]` (binding subject `id`) or `[r a b]` to a 3-triple."
  [id entry]
  (if (= 2 (count entry))
    [(first entry) id (second entry)]
    entry))

(defn- slot-triples
  "Emits `[rel id val]` triples for slot `s` on subject `id`, applying default
   when `use-default?` is true and checking `:required?` when `check-req?` is true."
  [id s slot-values {:keys [omit-default? check-req?]}]
  (let [k (:key s)
        rel (:rel s)
        has-val? (contains? slot-values k)
        has-default? (contains? s :default)
        raw (if has-val? (get slot-values k) (:default s))]
    (when (and check-req? (:required? s) (not has-val?) (not has-default?))
      (err/raise :models/missing-slot
                 (str "missing required slot `" k "` (" rel ")")
                 {:slot k :rel rel}))
    (cond
      (and omit-default? (not has-val?)) []
      (and omit-default? has-default? (= raw (:default s))) []
      (nil? raw) []
      (:multi? s) (mapv (fn [v] [rel id v]) (if (coll? raw) raw [raw]))
      :else [[rel id raw]])))

(defn compact-instance
  "Emits minimal compressed `[r a b]` triples for subject `id` across
   orthogonal `class-names`: emits class membership (`:isa-rel`, default `\"isa\"`)
   plus ONLY slot values differing from `:default`, omitting inherited `:fijas`."
  ([registry class-names id slot-values]
   (compact-instance registry class-names id slot-values {}))
  ([registry class-names id slot-values {:keys [isa-rel check-required?]
                                         :or {isa-rel "isa" check-required? false}}]
   (let [cnames (normalize-classes class-names)
         composed (mapv #(compose-class registry %) cnames)
         isa-ts (mapv (fn [nm] [isa-rel id {:term nm}]) cnames)
         seen-slots (atom #{})
         slot-ts (mapcat (fn [c]
                           (mapcat (fn [s]
                                     (when-not (contains? @seen-slots (:key s))
                                       (swap! seen-slots conj (:key s))
                                       (slot-triples id s slot-values
                                                     {:omit-default? true
                                                      :check-req? check-required?})))
                                   (:slots c)))
                         composed)]
     (vec (distinct (concat isa-ts slot-ts))))))

(defn expand-instance
  "Expands `class-names` for subject `id` and `slot-values` into full `[r a b]`
   triples including class membership, inherited `:fijas`, and slot defaults."
  ([registry class-names id slot-values]
   (expand-instance registry class-names id slot-values {}))
  ([registry class-names id slot-values {:keys [isa-rel check-required?]
                                         :or {isa-rel "isa" check-required? true}}]
   (let [cnames (normalize-classes class-names)
         composed (mapv #(compose-class registry %) cnames)
         isa-ts (mapv (fn [nm] [isa-rel id {:term nm}]) cnames)
         fija-ts (mapcat (fn [c] (map #(fija->triple id %) (:fijas c))) composed)
         seen-slots (atom #{})
         slot-ts (mapcat (fn [c]
                           (mapcat (fn [s]
                                     (when-not (contains? @seen-slots (:key s))
                                       (swap! seen-slots conj (:key s))
                                       (slot-triples id s slot-values
                                                     {:omit-default? false
                                                      :check-req? check-required?})))
                                   (:slots c)))
                         composed)]
     (vec (distinct (concat isa-ts fija-ts slot-ts))))))

(defn match-class
  "Inspects `[r a b]` `triples` in reverse using composed EDN descriptor `class-name`
   to find matching subjects and extract `{:id :values :missing}`.
   Opts: `:isa-rel` (default `\"isa\"`), `:require-isa?` (default false)."
  ([registry class-name triples]
   (match-class registry class-name triples {}))
  ([registry class-name triples {:keys [isa-rel require-isa?]
                                 :or {isa-rel "isa" require-isa? false}}]
   (let [c (compose-class registry class-name)
         tset (set triples)
         by-subj (group-by second triples)
         fixed-subjs (into #{}
                           (comp (map #(fija->triple nil %))
                                 (filter #(not (nil? (second %))))
                                 (map second))
                           (:fijas c))
         candidates (->> (keys by-subj)
                         (remove #(contains? fixed-subjs %))
                         distinct)]
     (vec
      (keep (fn [id]
              (let [req-fijas (mapv #(fija->triple id %) (:fijas c))
                    has-isa? (contains? tset [isa-rel id {:term class-name}])
                    fijas-ok? (every? #(contains? tset %) req-fijas)]
                (when (and fijas-ok?
                           (or (not require-isa?) has-isa?)
                           (or (seq req-fijas) has-isa?
                               (some (fn [s] (some #(= (:rel s) (first %)) (get by-subj id))) (:slots c))))
                  (let [subj-ts (get by-subj id)
                        by-rel (group-by first subj-ts)
                        extracted (reduce (fn [{:keys [vals missing]} s]
                                            (let [k (:key s)
                                                  bs (mapv #(nth % 2) (get by-rel (:rel s)))]
                                              (cond
                                                (seq bs)
                                                {:vals (assoc vals k (if (:multi? s) bs (first bs)))
                                                 :missing missing}

                                                (contains? s :default)
                                                {:vals (assoc vals k (:default s))
                                                 :missing missing}

                                                (:required? s)
                                                {:vals vals :missing (conj missing k)}

                                                :else
                                                {:vals vals :missing missing})))
                                          {:vals {} :missing []}
                                          (:slots c))]
                    {:id id
                     :values (:vals extracted)
                     :missing (:missing extracted)}))))
            (sort-by pr-str candidates))))))

(defn- format-node-text
  "Deterministically formats a canonical Ring 0 node map or scalar into readable text."
  [v]
  (cond
    (and (map? v) (:term v)) (str (:term v))
    (and (map? v) (get-in v [:anchor :path])) (str "at:" (get-in v [:anchor :path]))
    (and (map? v) (contains? v :literal)) (str (:literal v))
    (sequential? v) (str/join ", " (sort (map format-node-text v)))
    (set? v) (str/join ", " (sort (map format-node-text v)))
    :else (str v)))

(defn project-subgraph->markdown
  "Deterministically renders an instance described by orthogonal EDN `class-names`,
   subject `id`, and `slot-values` in `registry` into structured Markdown (heading,
   class lineage, sorted slot values with inherited defaults, and optional fixed
   relations section). Options: `{:title string :include-fijas? boolean}`."
  ([registry class-names id slot-values]
   (project-subgraph->markdown registry class-names id slot-values {}))
  ([registry class-names id slot-values {:keys [title include-fijas?]
                                         :or {include-fijas? true}}]
   (let [cnames (normalize-classes class-names)
         composed (mapv #(compose-class registry %) cnames)
         lineage (vec (distinct (mapcat :lineage composed)))
         seen-slots (atom #{})
         slots-ordered (vec
                        (mapcat (fn [c]
                                  (keep (fn [s]
                                          (when-not (contains? @seen-slots (:key s))
                                            (swap! seen-slots conj (:key s))
                                            s))
                                        (:slots c)))
                                composed))
         resolved-slots (->> slots-ordered
                             (keep (fn [s]
                                     (let [k (:key s)
                                           has-val? (contains? slot-values k)
                                           has-def? (contains? s :default)
                                           v (cond
                                               has-val? (get slot-values k)
                                               has-def? (:default s)
                                               :else nil)]
                                       (when (and (:required? s) (not has-val?) (not has-def?))
                                         (err/raise :models/missing-slot
                                                    (str "missing required slot `" k "` (" (:rel s) ")")
                                                    {:slot k :rel (:rel s)}))
                                       (when (some? v)
                                         [(name k) (format-node-text v)]))))
                             (sort-by first))
         fija-lines (when include-fijas?
                      (->> composed
                           (mapcat :fijas)
                           (map #(fija->triple id %))
                           distinct
                           (map (fn [[r a b]]
                                  (str "- " r " `" (format-node-text a) "` -> `" (format-node-text b) "`")))
                           sort))
         heading (or title (format-node-text id))
         sections (cond-> [(str "# " heading "\n\n"
                                "- **Classes:** " (str/join ", " cnames) "\n"
                                "- **Lineage:** " (str/join " -> " lineage))]
                    (seq resolved-slots)
                    (conj (str "## Slots\n\n"
                               (str/join "\n" (map (fn [[k v]] (str "- **" k ":** " v)) resolved-slots))))
                    (seq fija-lines)
                    (conj (str "## Fixed Relations\n\n"
                               (str/join "\n" fija-lines))))]
     (str (str/join "\n\n" sections) "\n"))))
