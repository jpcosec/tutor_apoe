(ns kimun.anchoring.marks
  "The state of a structural mark as EVIDENCE, with no identity (K1e, docs/v2/14
   §20–§21), for any language: a mark is `{:kind :locator :hash :label}`, and its
   state is read against the parts of the text now through two lookups the language
   supplies, so the table is the same whatever the source is:
   - `:anchor-at` `(fn [kind locator] part-or-nil)`: the part of `kind` at `locator`;
   - `:same-hash` `(fn [kind part h locator] [part …])`: the parts of `kind`, other
     than `part`, whose hash is `h` (the language decides what counts as elsewhere).
   A part is `{:locator :hash :lines?}`. Nothing here mints an id, writes a store or
   reads a file; the Markdown lookups (sections, blocks, spans, typed fields) are in
   `kimun.lib.markdown.anchors`.

   Also the anchors BELOW a field of a typed document (`field-anchors`), which depend
   on no language: they come from a payload, not from a text."
  (:require [kimun.base.interface.canon :as canon]))

(defn- nested-paths
  "Every key path under map `m`, with the value found there, as `[path value]`
   in sorted-key order (maps only: nothing inside a list)."
  [m prefix]
  (mapcat (fn [[k v]]
            (let [p (conj prefix k)]
              (cons [p v] (when (map? v) (nested-paths v p)))))
          (sort-by (comp str key) m)))

(defn field-anchors
  "Anchors BELOW a field, from the `payload` of a typed document (K1h): `{:items
   [{:locator {:field f :index i} :hash h}] :nested [{:locator {:field f :path
   [k …]} :hash h}]}`. An ITEM is each element of a field whose value is a list;
   a NESTED key is each key path under a field whose value is a map. The hash is
   `canon/digest` of the extracted value (canonical), never an identity: the
   index of an item shifts when something is inserted before it, exactly like
   a block ordinal. Merge the result into the text anchors to read marks of
   kind `:item` and `:nested` with `mark-states`/`advance-marks`."
  [host payload]
  (let [anchor (fn [loc v] {:locator loc :hash (canon/digest host v)})]
    (reduce-kv
     (fn [acc f v]
       (cond
         (sequential? v) (update acc :items into (map-indexed (fn [i x] (anchor {:field f :index i} x)) v))
         (map? v) (update acc :nested into (map (fn [[p x]] (anchor {:field f :path p} x)) (nested-paths v [])))
         :else acc))
     {:items [] :nested []}
     (into (sorted-map) payload))))

(defn- candidate
  "A candidate for a mark: its locator, why it is offered and, when the language
   knows them, its lines."
  [a reason]
  (cond-> {:locator (:locator a) :reason reason}
    (:lines a) (assoc :lines (:lines a))))

(defn mark-states
  "The state of every structural mark of `marks` (`{id {:kind :locator :hash
   :label}}`) read through `lookup` (`{:anchor-at :same-hash}`, see the namespace
   docstring), as `[{:id :kind :label :locator :status :candidates}]` sorted by id.

   - `:anchored` the locator resolves and the hash is the registered one;
   - `:mutated` it resolves to something else and the registered hash appears
     nowhere else (an edit in place is the default; a replacement is declared);
   - `:ambiguous` it resolves to something else AND the registered hash appears
     elsewhere: probably a shifted ordinal, never decided here;
   - `:missing` the locator does not resolve: no candidate when the hash is
     nowhere, the parts with that hash when it is elsewhere.

   Every candidate is a PROPOSAL `{:locator :reason :lines?}`, reason
   `:locator` or `:hash`; one-to-many lists all of them and never picks one."
  [{:keys [anchor-at same-hash]} marks]
  (vec (sort-by :id
                (for [[id m] marks]
                  (let [kind (:kind m)
                        loc (:locator m)
                        h (:hash m)
                        a (anchor-at kind loc)
                        others (same-hash kind a h loc)
                        status (cond (and a (= h (:hash a))) :anchored
                                     (and a (empty? others)) :mutated
                                     a :ambiguous
                                     :else :missing)
                        cands (cond-> []
                                (= :ambiguous status) (conj (candidate a :locator))
                                ;; an anchored mark has no candidates, even when its
                                ;; hash has a twin elsewhere: nothing is in doubt
                                (and (not= :anchored status) (seq others))
                                (into (map #(candidate % :hash) others)))]
                    {:id id :kind kind :label (:label m) :locator loc
                     :status status :candidates cands})))))

(defn advance-marks
  "The marks after a normal write, read through `lookup` against the text written:
   an `:anchored` mark stays as it is; a `:mutated` one records the new hash (same
   unit, same id, same locator: while the anchoring resolves a change is a
   mutation); `:ambiguous` and `:missing` are NOT touched; no id, locator or mark is
   ever removed here."
  [{:keys [anchor-at] :as lookup} marks]
  (let [states (into {} (map (juxt :id identity)) (mark-states lookup marks))]
    (into (sorted-map)
          (map (fn [[id m]]
                 (let [st (get states id)
                       new-hash (some-> (anchor-at (:kind m) (:locator m)) :hash)]
                   [id (if (and (= :mutated (:status st)) new-hash)
                         (assoc m :hash new-hash)
                         m)])))
          marks)))
