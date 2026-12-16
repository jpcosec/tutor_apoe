(ns kimun.links.parser
  "Finds the `[[links]]`, `![[transclusions]]` and `[pred:: [[links]]]` of a
   Markdown text with their exact offsets, in the grammar sldb v1 accepts
   (`sldb.links.parser`). Code spans and fenced code blocks are skipped: v1
   parsed a link inside code like any other, and that reported `[[x]]` written as
   an example (`` `[[x]]` `` in docs/v2/04, an EDN `[[id]]` in a table) as a
   broken link of the project (2026-12-13). Parity with v1 is suspended
   (decisión 54), so the kink goes."
  (:require [clojure.string :as str]))

(def link-pattern
  "A plain link or transclusion: group 1 is the optional `!`, group 2 the
   target text (everything up to the first `]`)."
  #"(!)?\[\[([^\]]+)\]\]")

(def inline-predicate-pattern
  "A predicate link `[pred:: [[t]]]` (or `[pred:: ![[t]]]`): group 1 the
   predicate, group 2 the optional `!`, group 3 the target text."
  #"\[([a-zA-Z0-9_-]+)::\s*(!)?\[\[([^\]]+)\]\]\]")

(defn matches
  "Non-overlapping matches of `re` in `text`, left to right, as
   `{:start :end :groups [g0 g1 …]}` (offsets in the platform's string units).
   A pure re-find loop, so it needs no platform matcher."
  [re text]
  (loop [from 0 acc []]
    (let [m (when (<= from (count text)) (re-find re (subs text from)))
          g (when m (if (string? m) [m] (vec m)))]
      (if-not g
        acc
        (let [start (+ from (str/index-of (subs text from) (first g)))
              end   (+ start (count (first g)))]
          (recur end (conj acc {:start start :end end :groups g})))))))

(defn- inline-link [predicate-types {:keys [start end groups]}]
  (let [[raw pred bang target] groups
        pred (str/trim pred)]
    {:raw raw :target (str/trim target) :start start :end end
     :kind (if bang :transclusion :predicate-link)
     :predicate pred
     :w5h1-type (get predicate-types pred "CUSTOM")}))

(defn- standard-link [{:keys [start end groups]}]
  (let [[raw bang target] groups]
    {:raw raw :target (str/trim target) :start start :end end
     :kind (if bang :transclusion :link)
     :predicate nil :w5h1-type nil}))

(def ^:private fence-pattern
  "A fenced code block: three or more backticks or tildes, its body, and the closing fence."
  #"(?s)(?:^|\n)[ \t]{0,3}(`{3,}|~{3,})[^\n]*\n.*?(?:\n[ \t]{0,3}\1[ \t]*(?=\n|$)|$)")

(defn- inline-code-ranges
  "The `[start end)` of the code spans of one `line`, `base` its offset in the document: a run
   of N backticks opens a span that the next run of exactly N backticks closes, so a run
   inside belongs to the inner span (`` `` `x` `` `` is one span over the whole of it). A run
   with no closing run of its length opens nothing. A code span does not cross a line break."
  [line base]
  (let [runs (loop [from 0 acc []]
               (let [i (clojure.string/index-of line "`" from)]
                 (if (nil? i)
                   acc
                   (let [n (loop [j i] (if (and (< j (count line)) (= \` (nth line j))) (recur (inc j)) j))
                         run {:start i :end n :len (- n i)}]
                     (recur n (conj acc run))))))]
    (loop [rs (vec runs) acc []]
      (if-let [r (first rs)]
        (let [k (first (keep-indexed (fn [i x] (when (= (:len x) (:len r)) i))
                                     (subvec rs 1)))]
          (if (nil? k)
            (recur (subvec rs 1) acc)
            (let [close (get (subvec rs 1) k)]
              (recur (subvec rs (+ k 2)) (conj acc [(+ base (:start r)) (+ base (:end close))])))))
        acc))))

(defn- code-ranges
  "The `[start end)` offsets of the fenced code blocks and inline code spans of `markdown`,
   in document order: a link there is an example or a literal, not a link of the document."
  [markdown]
  (let [scan (fn [re text base]
               (loop [from 0 acc []]
                 (let [m (when (< from (count text)) (re-find re (subs text from)))]
                   (if-not m
                     acc
                     (let [raw (if (string? m) m (first m))
                           start (+ from (or (clojure.string/index-of (subs text from) raw) 0))
                           end (+ start (count raw))]
                       (recur (max end (inc start)) (conj acc [(+ base start) (+ base end)])))))))
        fenced (scan fence-pattern markdown 0)
        lines (loop [from 0 acc []]
                (if (>= from (count markdown))
                  acc
                  (let [nl (or (clojure.string/index-of markdown "\n" from) (count markdown))]
                    (recur (inc nl) (conj acc [from (subs markdown from nl)])))))
        inline (vec (mapcat (fn [[base line]] (inline-code-ranges line base)) lines))]
    (vec (sort (concat fenced inline)))))

(defn- in-ranges?
  "True when `offset` falls inside one of the sorted `[start end)` `ranges`."
  [ranges offset]
  (boolean (some (fn [[s e]] (and (<= s offset) (< offset e))) ranges)))

(defn parse-links
  "Every link of `markdown`, as maps `{:raw :target :kind :start :end
   :predicate :w5h1-type}`. `:kind` is `:link`, `:transclusion` or
   `:predicate-link` (a `!` inside a predicate link makes it a
   `:transclusion`). `predicate-types` maps predicate name to its axis
   (default `\"CUSTOM\"`). As in v1, predicate links come first and plain
   links after, each group in document order; a plain match lying inside a
   predicate link is not reported twice."
  ([markdown] (parse-links markdown {}))
  ([markdown predicate-types]
   (let [pt     (or predicate-types {})
         code   (code-ranges markdown)
         in-code? (fn [{:keys [start]}] (in-ranges? code start))
         inline (into []
                      (comp (remove in-code?) (map (partial inline-link pt)))
                      (matches inline-predicate-pattern markdown))
         spans  (map (juxt :start :end) inline)
         inside? (fn [{:keys [start end]}]
                   (some (fn [[s e]] (and (<= s start) (<= end e))) spans))]
     (into inline
           (comp (remove in-code?) (remove inside?) (map standard-link))
           (matches link-pattern markdown)))))
