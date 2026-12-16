(ns kimun.projection.merge
  "Three-way merge of texts by lines (docs/v2/principios.md, \"Editar\"): a
   change is applied over the version that was seen, keeps what someone else
   touched elsewhere and shows the clash only when both touched the same lines.

   A text is split on \"\\n\" keeping a trailing empty line, so joining the
   lines back gives the same text byte for byte. Each side's changes against
   the base are hunks `{:from i :to j :lines [..]}` (base lines `[i, j)`
   replaced by `:lines`; an insertion has `i = j`), found with Myers' diff.
   Pure: no I/O, no dependencies."
  (:require [clojure.string :as str]))

(defn split-lines
  "The lines of `text` split on \"\\n\", keeping empty lines (also a trailing
   one), so `(str/join \"\\n\" (split-lines t))` is `t`. nil reads as \"\"."
  [text]
  (str/split (or text "") #"\n" -1))

(defn- myers-trace
  "The V vectors (diagonal k → furthest x) at the start of each round d of
   Myers' greedy diff of vectors `a` and `b`, up to the round that reaches the end."
  [a b]
  (let [n (count a) m (count b)]
    (loop [d 0 v {1 0} trace []]
      (let [trace (conj trace v)
            [v done?] (loop [k (- d) v v]
                        (if (> k d)
                          [v false]
                          (let [x0 (if (or (= k (- d))
                                           (and (not= k d) (< (get v (dec k) -1) (get v (inc k) -1))))
                                     (get v (inc k) 0)
                                     (inc (get v (dec k) -1)))
                                x (loop [x x0]
                                    (let [y (- x k)]
                                      (if (and (< x n) (< y m) (= (nth a x) (nth b y)))
                                        (recur (inc x))
                                        x)))
                                v (assoc v k x)]
                            (if (and (>= x n) (>= (- x k) m))
                              [v true]
                              (recur (+ k 2) v)))))]
        (if done? trace (recur (inc d) v trace))))))

(defn- matches
  "Ascending pairs `[i j]` with `(= (a i) (b j))` of a shortest edit script
   from `a` to `b`."
  [a b]
  (let [trace (myers-trace a b)]
    (loop [d (dec (count trace)) x (count a) y (count b) out ()]
      (if (neg? d)
        (vec out)
        (let [v (nth trace d)
              k (- x y)
              pk (if (or (= k (- d))
                         (and (not= k d) (< (get v (dec k) -1) (get v (inc k) -1))))
                   (inc k)
                   (dec k))
              px (get v pk 0)
              py (- px pk)
              [x y out] (loop [x x y y out out]
                          (if (and (> x px) (> y py))
                            (recur (dec x) (dec y) (conj out [(dec x) (dec y)]))
                            [x y out]))]
          (if (zero? d)
            (vec out)
            (recur (dec d) px py out)))))))

(defn hunks
  "The changes that turn line vector `base` into line vector `other`, as
   ascending, non-adjacent hunks `{:from :to :lines}`."
  [base other]
  (let [base (vec base) other (vec other)
        pairs (conj (matches base other) [(count base) (count other)])]
    (loop [[[i j] & more] pairs pi 0 pj 0 out []]
      (if (nil? i)
        out
        (let [out (if (or (< pi i) (< pj j))
                    (conj out {:from pi :to i :lines (subvec other pj j)})
                    out)]
          (recur more (inc i) (inc j) out))))))

(defn- overlap?
  "True when hunks `a` and `b` touch the same base lines: two ranges that
   intersect, an insertion strictly inside a range, or two insertions at the
   same point."
  [a b]
  (let [ins-a (= (:from a) (:to a)) ins-b (= (:from b) (:to b))]
    (cond
      (and ins-a ins-b) (= (:from a) (:from b))
      ins-a (< (:from b) (:from a) (:to b))
      ins-b (< (:from a) (:from b) (:to a))
      :else (and (< (:from a) (:to b)) (< (:from b) (:to a))))))

(defn- clusters
  "Tagged hunks (`:side` :ours or :theirs) grouped so that hunks overlapping
   one another, transitively, share a group. Ascending by base position."
  [tagged]
  (reduce (fn [groups h]
            (let [cur (peek groups)]
              (if (and cur (some #(overlap? % h) cur))
                (conj (pop groups) (conj cur h))
                (conj groups [h]))))
          []
          (sort-by (juxt :from :to) tagged)))

(defn- apply-hunks
  "Base lines `[from, to)` of `base` with the ascending hunks `hs` applied."
  [base from to hs]
  (loop [pos from [h & more] hs out []]
    (if (nil? h)
      (into out (subvec base pos to))
      (recur (:to h) more (-> out (into (subvec base pos (:from h))) (into (:lines h)))))))

(defn- resolve-cluster
  "A group of hunks as one hunk to apply (`{:hunk h}`) or a clash
   (`{:conflict c}`). One side only, or both sides with the very same change,
   applies; anything else clashes over the union of their base lines."
  [base group]
  (let [sides (group-by :side group)
        strip #(dissoc % :side)]
    (cond
      (= 1 (count sides))
      {:hunks (mapv strip group)}

      (and (= 2 (count group)) (= (strip (first group)) (strip (second group))))
      {:hunks [(strip (first group))]}

      :else
      (let [from (apply min (map :from group))
            to (apply max (map :to group))]
        {:conflict {:base-from from
                    :base-to to
                    :ours (apply-hunks base from to (:ours sides))
                    :theirs (apply-hunks base from to (:theirs sides))}}))))

(defn merge3
  "Three-way merge by lines of texts `base`, `ours` and `theirs` (nil reads
   as \"\"). When the changes of both sides against `base` do not touch the
   same lines returns `{:merged text}` with both applied (an identical change
   on both sides is applied once). Otherwise returns `{:conflicts [..]}`, each
   `{:base-from i :base-to j :ours [lines] :theirs [lines]}`: base lines
   `[i, j)` (0-based, end exclusive) and what each side made of them."
  [base ours theirs]
  (let [b (split-lines base)
        tagged (concat (map #(assoc % :side :ours) (hunks b (split-lines ours)))
                       (map #(assoc % :side :theirs) (hunks b (split-lines theirs))))
        resolved (map #(resolve-cluster b %) (clusters tagged))
        conflicts (vec (keep :conflict resolved))]
    (if (seq conflicts)
      {:conflicts conflicts}
      {:merged (str/join "\n" (apply-hunks b 0 (count b) (vec (mapcat :hunks resolved))))})))
