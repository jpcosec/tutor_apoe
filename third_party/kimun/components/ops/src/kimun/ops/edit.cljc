(ns kimun.ops.edit
  "Pure text-edit engine of the SDK `edit-file!` (ported from the legos
   `fs-edit` piece): every `old` is matched against the ORIGINAL snapshot,
   exact first and then with fallbacks (trimmed lines,
   whitespace-normalized, indentation-insensitive, typographic quotes
   normalized to ASCII); each fallback must still be unique (unless the
   edit carries `:replace-all?`), spans must not overlap, and a fallback
   match is refused when its span is much larger than `old` — the legos
   span guard: more than twice as many lines as `old`
   (`> (line-count span) (* 2 (max 1 (line-count old)))`). CRLF files
   keep CRLF. Errors are typed `:edit/missing`, `:edit/ambiguous`,
   `:edit/overlap`, `:edit/span-too-large` and `:edit/invalid`, always
   naming the edit index in `:edit`."
  (:require [clojure.string :as str]
            [kimun.base.interface.err :as err])
  (:import [java.text Normalizer Normalizer$Form]))

(defn- fail! [type msg data]
  (err/raise type msg data))

(defn- getk [m k]
  (let [v (get m k)] (if (some? v) v (get m (name k)))))

(defn normalize-edits
  "`edits` as `[{:old :new :replace-all?}]`: a non-empty sequential of maps
   with string `:old`/`:new` (string keys accepted too, as they arrive
   from JSON surfaces). Raises `:edit/invalid` naming the index."
  [edits]
  (when-not (and (sequential? edits) (seq edits))
    (fail! :edit/invalid "edit-file! needs a non-empty edits list of {:old :new}" {}))
  (vec (map-indexed
        (fn [i e]
          (when-not (map? e)
            (fail! :edit/invalid (str "edits[" i "] must be a map {:old :new}") {:edit i}))
          (let [o (getk e :old) n (getk e :new)]
            (when-not (string? o)
              (fail! :edit/invalid (str "edits[" i "] needs a string :old") {:edit i}))
            (when-not (string? n)
              (fail! :edit/invalid (str "edits[" i "] needs a string :new") {:edit i}))
            {:old o :new n :replace-all? (boolean (getk e :replace-all?))}))
        edits)))

;; --- matchers ------------------------------------------------------------

(defn- index-all [^String text ^String needle]
  (if (str/blank? needle)
    []
    (loop [from 0 acc []]
      (let [i (.indexOf text needle (int from))]
        (if (neg? i) acc (recur (+ i (count needle)) (conj acc [i (+ i (count needle))])))))))

(defn- line-starts
  "Start offset of every line of `text` (lines split on \\n)."
  [^String text]
  (loop [i 0 acc [0]]
    (let [j (.indexOf text "\n" (int i))]
      (if (neg? j) acc (recur (inc j) (conj acc (inc j)))))))

(defn- block-matches
  "Spans of whole-line windows of `text` whose `norm`alized lines equal those of `old`."
  [text old norm]
  (let [lines (vec (str/split text #"\n" -1))
        olines (vec (str/split (str/replace old #"\n+$" "") #"\n" -1))
        k (count olines)
        starts (line-starts text)
        want (norm olines)]
    (vec (for [i (range 0 (inc (- (count lines) k)))
               :when (= want (norm (subvec lines i (+ i k))))
               :let [s (nth starts i)
                     e (+ s (count (str/join "\n" (subvec lines i (+ i k)))))]]
           [s e]))))

(defn- norm-trim [ls] (mapv str/trim ls))
(defn- norm-dedent [ls]
  (let [indents (keep #(when-not (str/blank? %) (count (re-find #"^[ \t]*" %))) ls)
        m (if (seq indents) (apply min indents) 0)]
    (mapv #(if (str/blank? %) "" (subs % (min m (count %)))) ls)))

(def ^:private typo
  (into {} (map (fn [[from to]] [(char from) (char to)]))
        [[0x201C 34] [0x201D 34] [0x201E 34] [0x2018 39] [0x2019 39] [0x201A 39]
         [0x2013 45] [0x2014 45] [0x2212 45] [0x00A0 32] [0x2009 32] [0x202F 32]]))

(defn- ascii-char-map
  "Length-preserving map of typographic quotes, dashes and spaces to ASCII."
  [s] (apply str (map #(get typo % %) s)))

(defn- nfkc [s] (ascii-char-map (Normalizer/normalize ^String s Normalizer$Form/NFKC)))
(defn- norm-nfkc [ls] (mapv #(str/trim (nfkc %)) ls))

(defn- squash
  "Collapses every whitespace run of `s` to one space; also returns, per
   squashed char, `[orig-start orig-end]` so a match maps back to a span
   of the original (a match may cross lines, which the span guard sees)."
  [^String s]
  (let [n (count s)]
    (loop [i 0 sb (StringBuilder.) starts [] ends []]
      (if (>= i n)
        {:squashed (str sb) :starts starts :ends ends}
        (let [c (.charAt s (int i))]
          (if (Character/isWhitespace c)
            (let [j (loop [j (inc i)]
                      (if (and (< j n) (Character/isWhitespace (.charAt s (int j))))
                        (recur (inc j)) j))]
              (recur j (.append sb \space) (conj starts i) (conj ends j)))
            (recur (inc i) (.append sb c) (conj starts i) (conj ends (inc i)))))))))

(defn- squash-string [s]
  (str/replace s #"\s+" " "))

(defn- ws-matches
  "Spans of `old` in `text` under whitespace normalization: both squashed
   (every whitespace run one space, newlines included) and searched."
  [text old]
  (let [{:keys [squashed starts ends]} (squash text)
        needle (squash-string old)]
    (mapv (fn [[s e]] [(nth starts s) (nth ends (dec e))])
          (index-all squashed needle))))

(defn find-spans
  "`{:matcher kw :spans [[s e]...]}` of `old` in `text` using the first matcher that
   finds anything, in this order: `:exact`, `:line-trimmed`,
   `:whitespace-normalized`, `:indentation-flexible`, `:typographic`.
   Spans empty (matcher nil) when none does."
  [text old]
  (let [try-matchers
        [[:exact #(index-all text old)]
         [:line-trimmed #(block-matches text old norm-trim)]
         [:whitespace-normalized #(ws-matches text old)]
         [:indentation-flexible #(block-matches text old (comp norm-dedent (fn [ls] (mapv str/trimr ls))))]
         [:typographic #(let [t (ascii-char-map text) o (ascii-char-map old)]
                          (if (and (= (count t) (count text)) (seq (index-all t o)))
                            (index-all t o)
                            (block-matches text old norm-nfkc)))]]]
    (or (some (fn [[k f]] (let [s (f)] (when (seq s) {:matcher k :spans s}))) try-matchers)
        {:matcher nil :spans []})))

(defn- line-count [s] (count (str/split-lines s)))

(defn span-too-large?
  "The legos span guard: a non-exact match whose span has more than twice
   the lines of `old` (max 1). True when the guard refuses the match."
  [text span old]
  (let [[s e] span]
    (> (line-count (subs text s e)) (* 2 (max 1 (line-count old))))))

(defn- line-no [^String text offset]
  (inc (count (filter #{\newline} (subs text 0 offset)))))

(defn apply-edits
  "Applies `edits` (`[{:old :new :replace-all?}]`, or `{:replace-all?}`
   in `opts` for every edit) to `original`, matching every `old` against
   the original snapshot. Returns `{:text :diff :matchers :replacements}`
   — `:matchers` names, per edit, the matcher that found it — or raises
   a typed `:edit/*` error naming the edit index; on any error nothing
   is applied by the caller. `path` only decorates messages."
  [original edits {:keys [replace-all? path] :or {path "the file"}}]
  (let [edits (normalize-edits edits)
        crlf? (and (str/includes? original "\r\n") (not (re-find #"(?<!\r)\n" original)))
        text (if crlf? (str/replace original "\r\n" "\n") original)
        norm-nl (fn [s] (str/replace s "\r\n" "\n"))
        found
        (vec
         (map-indexed
          (fn [i {:keys [old new replace-all?]}]
            (let [o (norm-nl old) n (norm-nl new)
                  replace-all? (or replace-all? replace-all?)]
              (when (str/blank? o)
                (fail! :edit/invalid (str "edits[" i "].old is empty; the old text must be non-empty") {:edit i}))
              (when (= o n)
                (fail! :edit/invalid (str "edits[" i "]: old and new are identical, nothing to change") {:edit i}))
              (let [{:keys [matcher spans]} (find-spans text o)]
                (when (empty? spans)
                  (fail! :edit/missing
                         (str "Could not find the text of edits[" i "] in " path
                              ". The old text must match the file; it was tried exactly and with flexible"
                              " whitespace, indentation and quote matching. Read the file again and copy the lines.")
                         {:edit i}))
                (when (and (> (count spans) 1) (not replace-all?))
                  (fail! :edit/ambiguous
                         (str "Found " (count spans) " occurrences of the text of edits[" i "] in " path
                              ". The text must be unique: add surrounding context to old, or set :replace-all? on the edit.")
                         {:edit i :occurrences (count spans)}))
                (when (not= :exact matcher)
                  (doseq [span spans]
                    (when (span-too-large? text span o)
                      (let [[s e] span]
                        (fail! :edit/span-too-large
                               (str "edits[" i "] matched a span much larger than old (" (line-count (subs text s e))
                                    " lines vs " (line-count o) "); refusing the flexible match. Give old exactly as in the file.")
                               {:edit i})))))
                {:i i :matcher matcher :new n :spans spans
                 :flex? (not= :exact matcher)})))
          edits))
        all (sort-by first (mapcat (fn [{:keys [i spans] :as f}] (map (fn [sp] (assoc f :span sp :i i)) spans)) found))]
    (doseq [[a b] (partition 2 1 all)]
      (when (< (first (:span b)) (second (:span a)))
        (fail! :edit/overlap (str "edits[" (:i a) "] and edits[" (:i b) "] overlap in " path "; merge them into one edit")
               {:edits [(:i a) (:i b)] :edit (:i b)})))
    (let [result (loop [[{[s e] :span n :new flex? :flex?} & more] all pos 0 sb (StringBuilder.)]
                   (if-not s
                     (str (.append sb (subs text pos)))
                     (let [n (if (and flex? (str/ends-with? n "\n")) (subs n 0 (dec (count n))) n)]
                       (recur more e (-> sb (.append (subs text pos s)) (.append n))))))
          diff (str/join "\n"
                         (for [{:keys [span] :as f} all
                               :let [[s e] span old (subs text s e)]]
                           (str "@@ line " (line-no text s) " @@\n"
                                (str/join "\n" (map #(str "-" %) (str/split old #"\n" -1))) "\n"
                                (str/join "\n" (map #(str "+" %) (str/split (:new f) #"\n" -1))))))]
      {:text (if crlf? (str/replace result "\n" "\r\n") result)
       :diff diff
       :matchers (mapv :matcher found)
       :replacements (count all)})))
