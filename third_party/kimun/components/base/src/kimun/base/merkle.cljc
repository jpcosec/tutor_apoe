(ns kimun.base.merkle
  "Pure Ring 0 hierarchical Merkle tree over normalized workspace paths for O(1)
   unchanged-tree short-circuiting and branch-pruned diffing."
  (:require [clojure.string :as str]
            [kimun.base.canon :as canon]))

(defn normalize-path
  "Normalizes relative path `p` to forward slashes without leading `./`."
  [p]
  (-> (str p)
      (str/replace "\\" "/")
      (str/replace #"^(\./)+" "")
      (str/replace #"/+$" "")))

(defn- parent-dir
  "Returns the parent directory of normalized path `p`, `\"\"` for top-level entries,
   or nil when `p` is already the root `\"\"`."
  [p]
  (when (not= "" p)
    (let [i (str/last-index-of p "/")]
      (if (some? i)
        (subs p 0 i)
        ""))))

(defn- path-depth
  "Segment depth of normalized directory `d` (`\"\"` has depth 0)."
  [d]
  (if (= "" d)
    0
    (count (str/split d #"/"))))

(defn- child-name
  "Returns the final segment of normalized path `p`."
  [p]
  (if-let [i (str/last-index-of p "/")]
    (subs p (inc i))
    p))

(defn build-tree
  "Builds a deterministic hierarchical Merkle tree `{:root :branches :leaves}` from
   `leaf-map` (`{path value}`) under `host`, hashing directories bottom-up."
  [host leaf-map]
  (let [norm-leaves (persistent!
                     (reduce-kv (fn [m k v]
                                  (let [np (normalize-path k)]
                                    (if (str/blank? np)
                                      m
                                      (assoc! m np (if (string? v) v (canon/digest host v))))))
                                (transient {})
                                (or leaf-map {})))
        leaf-parents (persistent!
                      (reduce-kv (fn [m np h]
                                   (let [pd (or (parent-dir np) "")]
                                     (assoc! m pd (assoc (get m pd {}) (child-name np) [:leaf h]))))
                                 (transient {})
                                 norm-leaves))
        all-dirs (loop [frontier (set (keys leaf-parents))
                        seen #{""}]
                   (let [next-dirs (into #{} (keep parent-dir) (remove #{""} frontier))
                         unseen (into #{} (remove seen) next-dirs)]
                     (if (empty? unseen)
                       (into seen frontier)
                       (recur unseen (into seen frontier)))))
        dir-children (reduce (fn [m d]
                               (if-let [pd (parent-dir d)]
                                 (update m pd (fnil conj []) d)
                                 m))
                             {}
                             (remove #{""} all-dirs))
        ordered-dirs (sort-by (juxt (comp - path-depth) identity) all-dirs)
        branches (reduce (fn [b d]
                           (let [leaf-entries (for [[nm tag-h] (get leaf-parents d)]
                                                [nm (first tag-h) (second tag-h)])
                                 sub-entries (for [sub (get dir-children d)]
                                               [(child-name sub) :dir (get b sub)])
                                 children (vec (sort-by first (concat leaf-entries sub-entries)))
                                 dh (canon/digest host {:dir d :children children})]
                             (assoc b d dh)))
                         {}
                         ordered-dirs)]
    {:root (get branches "")
     :branches branches
     :leaves norm-leaves}))

(defn diff-trees
  "Compares `old-tree` and `new-tree`, short-circuiting in O(1) when `:root` hashes
   match and pruning leaves outside changed branches. Returns `{:changed?
   :changed-branches :changed-leaves :deleted-leaves}`."
  [old-tree new-tree]
  (let [old-root (:root old-tree)
        new-root (:root new-tree)]
    (if (and (some? old-root) (= old-root new-root))
      {:changed? false
       :changed-branches #{}
       :changed-leaves #{}
       :deleted-leaves #{}}
      (let [old-branches (or (:branches old-tree) {})
            new-branches (or (:branches new-tree) {})
            old-leaves (or (:leaves old-tree) {})
            new-leaves (or (:leaves new-tree) {})
            all-bs (into (set (keys old-branches)) (keys new-branches))
            changed-bs (into #{}
                             (filter #(not= (get old-branches %) (get new-branches %)))
                             all-bs)
            in-changed-branch? (fn [p] (contains? changed-bs (or (parent-dir p) "")))
            changed-leaves (into #{}
                                 (keep (fn [[p h]]
                                         (when (and (in-changed-branch? p)
                                                    (not= h (get old-leaves p)))
                                           p)))
                                 new-leaves)
            deleted-leaves (into #{}
                                 (keep (fn [[p _]]
                                         (when (and (in-changed-branch? p)
                                                    (not (contains? new-leaves p)))
                                           p)))
                                 old-leaves)]
        {:changed? true
         :changed-branches changed-bs
         :changed-leaves changed-leaves
         :deleted-leaves deleted-leaves}))))
