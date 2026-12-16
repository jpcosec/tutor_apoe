(ns kimun.analysis.search
  "Pure Ring 1 free-text section search, literal/regex line search, and
   graph-boosted Okapi BM25 ranking over workspace documents."
  (:require [clojure.set :as set]
            [clojure.string :as str]))

(def ^:private token-pattern
  "Matches Unicode-friendly alphanumeric word tokens."
  #"[A-Za-z0-9_áéíóúüñÁÉÍÓÚÜÑ]+")

(defn tokenize
  "Lowercases and splits `text` into normalized search tokens."
  [text]
  (if (str/blank? (str text))
    []
    (->> (re-seq token-pattern (str/lower-case (str text)))
         (filterv (fn [t] (or (> (count t) 1) (re-matches #"\d+" t)))))))

(defn- fence-marker
  "Returns fence char (backtick or tilde) and length if trimmed line opens/closes a fenced block."
  [trimmed-line]
  (when-let [[_ ch] (re-matches #"^(`{3,}|~{3,}).*" trimmed-line)]
    [(.charAt ^String ch 0) (count ch)]))

(defn extract-sections
  "Extracts Markdown ATX headings from `text` at `path` (skipping fenced code
   blocks), preserving hierarchical `:section-path` and anchor locators."
  [path text]
  (let [lines (str/split-lines (str text))]
    (loop [idx 0
           fence nil
           stack []
           acc []]
      (if (>= idx (count lines))
        acc
        (let [line (nth lines idx)
              trimmed (str/triml line)
              fm (fence-marker trimmed)]
          (cond
            (and (nil? fence) fm)
            (recur (inc idx) fm stack acc)

            (and fence fm (= (first fence) (first fm)) (>= (second fm) (second fence)))
            (recur (inc idx) nil stack acc)

            fence
            (recur (inc idx) fence stack acc)

            :else
            (if-let [[_ hashes raw-title] (re-matches #"^(#{1,6})\s+(.*?)\s*#*\s*$" trimmed)]
              (let [level (count hashes)
                    title (str/trim raw-title)
                    stack' (conj (filterv #(< (:level %) level) stack)
                                 {:level level :title title})
                    sec-path (mapv :title stack')]
                (recur (inc idx) nil stack'
                       (conj acc {:path (str path)
                                  :title title
                                  :level level
                                  :line (inc idx)
                                  :section-path sec-path
                                  :anchor {:path (str path) :locator sec-path}})))
              (recur (inc idx) nil stack acc))))))))

(defn- path-allowed?
  "True when `path` satisfies optional `:path-prefix` filter."
  [path path-prefix]
  (or (nil? path-prefix)
      (str/blank? (str path-prefix))
      (str/starts-with? (str path) (str path-prefix))))

(defn sections-find
  "Searches Markdown headings across `docs` (`[{:path :text}]`) for `query`.
   Scores exact phrase matches and normalized token overlap across section
   title and full heading path. Options: `:limit` (default 20), `:path-prefix`."
  ([docs query] (sections-find docs query {}))
  ([docs query {:keys [limit path-prefix] :or {limit 20}}]
   (let [q-str (str/trim (str/lower-case (str query)))
         q-tokens (set (tokenize query))]
     (if (and (str/blank? q-str) (empty? q-tokens))
       []
       (->> docs
            (filter #(path-allowed? (:path %) path-prefix))
            (mapcat (fn [{:keys [path text]}]
                      (extract-sections path text)))
            (keep (fn [{:keys [title section-path] :as sec}]
                    (let [t-low (str/lower-case title)
                          p-low (str/lower-case (str/join " / " section-path))
                          s-tokens (set (concat (tokenize title) (mapcat tokenize section-path)))
                          overlap (count (set/intersection q-tokens s-tokens))
                          phrase-hit? (str/includes? p-low q-str)
                          title-exact? (= t-low q-str)]
                      (when (or title-exact? phrase-hit? (pos? overlap))
                        (let [score (+ (if title-exact? 5.0 0.0)
                                       (if phrase-hit? 2.0 0.0)
                                       (if (seq q-tokens)
                                         (/ (double overlap) (double (count q-tokens)))
                                         0.0))]
                          (assoc sec :score score))))))
            (sort-by (fn [{:keys [score path line]}] [(- score) path line]))
            (take limit)
            vec)))))

(defn repo-text-search
  "Deterministic line-level text or regex search over `docs` (`[{:path :text}]`).
   Options: `:case-sensitive?` (false), `:regex?` (false), `:path-prefix`, `:limit` (50)."
  ([docs query] (repo-text-search docs query {}))
  ([docs query {:keys [case-sensitive? regex? path-prefix limit]
                :or {case-sensitive? false regex? false limit 50}}]
   (let [q (str query)]
     (if (str/blank? q)
       []
       (let [pat (re-pattern
                  (str (when-not case-sensitive? "(?i)")
                       (if regex? q (java.util.regex.Pattern/quote q))))]
         (->> docs
              (filter #(path-allowed? (:path %) path-prefix))
              (mapcat (fn [{:keys [path text]}]
                        (keep-indexed
                         (fn [idx line]
                           (let [ms (re-seq pat line)]
                             (when (seq ms)
                               {:path (str path)
                                :line (inc idx)
                                :text line
                                :score (count ms)
                                :matches (mapv #(if (string? %) % (first %)) ms)})))
                         (str/split-lines (str text)))))
              (sort-by (fn [{:keys [score path line]}] [(- score) path line]))
              (take limit)
              vec))))))

(defn corpus-rank
  "Ranks `docs` (`[{:path :text}]`) against `query` using Okapi BM25 combined with
   an optional graph-neighbor score boost from `:graph-neighbors` (`{path #{neighbor...}}`).
   Options: `:k1` (1.5), `:b` (0.75), `:graph-boost` (0.25), `:path-prefix`, `:limit` (20)."
  ([docs query] (corpus-rank docs query {}))
  ([docs query {:keys [k1 b graph-neighbors graph-boost path-prefix limit]
                :or {k1 1.5 b 0.75 graph-boost 0.25 limit 20}}]
   (let [q-terms (vec (distinct (tokenize query)))
         filtered (->> docs
                       (filter #(path-allowed? (:path %) path-prefix))
                       (mapv (fn [{:keys [path text]}]
                               (let [toks (tokenize text)
                                     tf (frequencies toks)]
                                 {:path (str path)
                                  :len (count toks)
                                  :tf tf}))))
         n-docs (count filtered)]
     (if (or (empty? q-terms) (zero? n-docs))
       []
       (let [avgdl (max 1.0 (/ (double (reduce + (map :len filtered))) (double n-docs)))
             df (into {}
                      (for [t q-terms]
                        [t (count (filter #(pos? (get-in % [:tf t] 0)) filtered))]))
             idf (into {}
                       (for [[t cnt] df]
                         [t (Math/log (+ 1.0 (/ (+ (- n-docs cnt) 0.5) (+ cnt 0.5))))]))
             lexical-entries
             (mapv (fn [{:keys [path len tf]}]
                     (let [matched (filterv #(pos? (get tf % 0)) q-terms)
                           lex (reduce (fn [acc t]
                                         (let [freq (double (get tf t 0))
                                               term-idf (get idf t 0.0)
                                               denom (+ freq (* k1 (+ (- 1.0 b) (* b (/ (double len) avgdl)))))]
                                           (+ acc (* term-idf (/ (* freq (+ k1 1.0)) (max 1e-9 denom))))))
                                       0.0
                                       matched)]
                       {:path path
                        :lexical-score lex
                        :matched-terms matched}))
                   filtered)
             lex-by-path (into {} (map (juxt :path :lexical-score)) lexical-entries)]
         (->> lexical-entries
              (keep (fn [{:keys [path lexical-score matched-terms]}]
                      (let [nbrs (remove #(= % path) (get graph-neighbors path))
                            nbr-sum (reduce + 0.0 (map #(get lex-by-path % 0.0) nbrs))
                            boost (if (seq nbrs)
                                    (* (double graph-boost) (/ nbr-sum (double (count nbrs))))
                                    0.0)
                            total (+ lexical-score boost)]
                        (when (or (pos? lexical-score) (pos? boost))
                          {:path path
                           :score total
                           :lexical-score lexical-score
                           :graph-boost boost
                           :matched-terms matched-terms}))))
              (sort-by (fn [{:keys [score lexical-score path]}] [(- score) (- lexical-score) path]))
              (take limit)
              vec))))))
