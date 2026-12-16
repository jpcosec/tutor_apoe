(ns kimun.ops.sdk.grep
  "Content search over the project files (the SDK `grep`): a pure-Clojure
   `rg` over the files kimun already lists (tracked plus untracked
   non-ignored, via `kimun.ops.sdk.files/repo-file-list`, which shells git
   `ls-files` and falls back to a walk), skipping binary files. Read-only:
   nothing here writes."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.declare.interface.include :as include]
            [kimun.ports.interface.git :as gitport]
            [kimun.ops.sdk.files :as sdk-files]))

(defn- usage!
  "Raises the typed usage error every bad `grep` argument gets (`:cli/usage`, exit 6)."
  [message data]
  (err/raise :cli/usage message (merge {:group "grep"} data)))

(defn- clean-path
  "Normalizes `p` the way project paths are written: `/` separators, no leading `./`."
  [p]
  (-> (str p)
      (str/replace "\\" "/")
      (str/replace #"^(\./)+" "")))

(defn- bool-opt
  "The boolean value of option `k`, or a usage error when it is present and not boolean."
  [opts k]
  (let [v (get opts k)]
    (when (some? v)
      (when-not (boolean? v)
        (usage! (str "grep :" (name k) " must be a boolean, got " (pr-str v))
                {:option k :value v}))
      v)))

(defn- int-opt
  "The integer value of option `k` (a string of digits is accepted, as the CLI passes
   `--limit 3` as text), checked against `ok?`; a usage error naming `k` otherwise."
  [opts k ok? want]
  (let [v (get opts k)
        n (cond
            (nil? v) nil
            (integer? v) (long v)
            (and (string? v) (re-matches #"-?\d+" (str/trim v))) (Long/parseLong (str/trim v))
            :else nil)]
    (when (some? v)
      (when-not (and n (ok? n))
        (usage! (str "grep :" (name k) " must be " want ", got " (pr-str v))
                {:option k :value v})))
    n))

(defn- globs-of
  "The include globs of `:glob` (one string or a sequence of them), cleaned;
   a usage error on a blank or non-string entry."
  [opts]
  (let [raw (get opts :glob)
        xs (cond
             (nil? raw) []
             (string? raw) [raw]
             (sequential? raw) (vec raw)
             :else (usage! (str "grep :glob must be a string or a sequence of strings, got " (pr-str raw))
                           {:option :glob :value raw}))]
    (doseq [g xs]
      (when-not (and (string? g) (not (str/blank? g)))
        (usage! (str "grep :glob entries must be non-blank strings, got " (pr-str g))
                {:option :glob :value g})))
    (mapv clean-path xs)))

(defn normalize-opts
  "Validates `(grep pattern opts)` arguments and returns the normalized options
   `{:literal :ignore-case :context :limit :globs}` (`:limit` nil is unlimited).
   A missing/blank pattern, a bad option type, a non-positive `:limit`, a negative
   `:context` or a blank glob is `:cli/usage`."
  [pattern opts]
  (let [opts (or opts {})]
    (when-not (string? pattern)
      (usage! (str "grep pattern must be a string, got " (pr-str pattern)) {:pattern pattern}))
    (when (str/blank? pattern)
      (usage! "grep pattern must not be blank" {:pattern pattern}))
    (when-not (map? opts)
      (usage! (str "grep options must be a map, got " (pr-str opts)) {:options opts}))
    {:literal (boolean (bool-opt opts :literal))
     :ignore-case (boolean (bool-opt opts :ignore-case))
     :context (or (int-opt opts :context #(<= 0 %) "a non-negative integer") 0)
     :limit (int-opt opts :limit pos? "a positive integer")
     :globs (globs-of opts)}))

(defn compile-pattern
  "The matcher of `pattern` under `{:literal :ignore-case}`: a function
   `(fn [line] start-index-or-nil)` of the first match in a line. A malformed
   regular expression is `:cli/usage` naming the pattern."
  [pattern {:keys [literal ignore-case]}]
  (if literal
    (let [needle (if ignore-case (str/lower-case pattern) pattern)]
      (fn [line]
        (let [hay (if ignore-case (str/lower-case line) line)
              i (str/index-of hay needle)]
          (when i i))))
    (let [pat (try (java.util.regex.Pattern/compile
                    pattern
                    (if ignore-case java.util.regex.Pattern/CASE_INSENSITIVE 0))
                   (catch java.util.regex.PatternSyntaxException e
                     (usage! (str "bad regular expression " (pr-str pattern) ": " (.getMessage e))
                             {:pattern pattern :detail (.getMessage e)})))]
      (fn [line]
        (let [m (.matcher pat line)]
          (when (.find m) (.start m)))))))

(defn binary-bytes?
  "True when `bs` (a byte array) holds a NUL byte: the file is binary and grep skips it."
  [bs]
  (boolean (some #(zero? %) bs)))

(defn- doc-text
  "`{:path :bytes|:text}` as text, or nil when the bytes are binary (skipped)."
  [{:keys [bytes text]}]
  (cond
    (some? text) (when-not (str/includes? text "\u0000") text)
    (some? bytes) (when-not (binary-bytes? bytes)
                    (String. ^bytes bytes "UTF-8"))
    :else nil))

(defn matches-in-doc
  "The matches of `matcher` in one document `{:path :text|:bytes}` at `context`
   lines: `[{:path :line :column :text :before [..] :after [..]}]` in line order,
   one per matching line (its first match), `:before`/`:after` clipped at the
   file edges. A binary document gives []."
  [{:keys [path] :as doc} matcher context]
  (if-let [text (doc-text doc)]
    (let [lines (vec (str/split-lines text))
          total (count lines)]
      (vec (keep-indexed
            (fn [idx line]
              (when-let [start (matcher line)]
                {:path (clean-path path)
                 :line (inc idx)
                 :column (inc start)
                 :text line
                 :before (vec (subvec lines (max 0 (- idx context)) idx))
                 :after (vec (take context (drop (inc idx) lines)))}))
            lines)))
    []))

(defn search-docs
  "Searches `docs` (`[{:path :bytes|:text}]`, taken in path order) for `pattern`
   under `opts` (`:literal`, `:ignore-case`, `:glob` one or more include globs in
   kimun's glob syntax, `:context` N, `:limit` N) and answers
   `{:matches [...] :files-searched n :truncated bool}`. Deterministic: paths
   sorted, then lines. `:files-searched` counts the non-binary, glob-matching
   files actually examined; with `:limit`, scanning stops at the first match
   beyond it, which is what `:truncated true` reports."
  [docs pattern opts]
  (let [{:keys [literal ignore-case context limit globs] :as norm} (normalize-opts pattern opts)
        matcher (compile-pattern pattern norm)
        glob-rxs (mapv #(include/compile-glob %) globs)
        allowed? (fn [p] (or (empty? glob-rxs)
                             (boolean (some #(re-matches % (clean-path p)) glob-rxs))))
        candidates (->> docs
                        (filter #(allowed? (:path %)))
                        (sort-by #(clean-path (:path %))))]
    (loop [pending (seq candidates)
           searched 0
           found []]
      (if (or (nil? pending)
              (and limit (> (count found) limit)))
        {:matches (if limit (vec (take limit found)) found)
         :files-searched searched
         :truncated (boolean (and limit (> (count found) limit)))}
        (let [doc (first pending)
              text (doc-text doc)]
          (if (nil? text)
            ;; binary (or content-less): skipped, not searched
            (recur (next pending) searched found)
            (let [here (matches-in-doc doc matcher context)]
              (recur (next pending)
                     (inc searched)
                     (if (and limit (> (+ (count found) (count here)) limit))
                       ;; enough to know there is one more: keep one extra witness
                       (into found (take (inc (- limit (count found))) here))
                       (into found here))))))))))

(defn grep-project
  "Runs `grep` over the project at `root`: the file list is
   `repo-file-list` (git tracked plus untracked non-ignored, else a walk;
   `.git`/`.kimun` excluded), filtered by `:glob`, binary files skipped.
   `(grep-project root pattern opts)` answers what `search-docs` answers.
   Read-only: it never writes."
  [root pattern opts]
  (let [paths (sdk-files/repo-file-list root)
        ;; read lazily per candidate inside search-docs? read-all-bytes eagerly here;
        ;; files are the project's own, and a file that vanishes is skipped (nil bytes
        ;; would be filtered by doc-text as content-less, not searched)
        docs (keep (fn [p]
                     (try
                       {:path p :bytes (fs/read-all-bytes (fs/path root p))}
                       (catch Exception _ nil)))
                   paths)]
    (search-docs docs pattern opts)))

(defn project-root-for
  "The root `grep` searches from `cwd`: the nearest ancestor holding `kimun/`,
   else the top of the git work tree `cwd` is in, else `cwd` itself (the same
   rule `declare` uses). Absolute real path as a string."
  [cwd]
  (let [cwd (fs/real-path (fs/absolutize (str cwd)))
        with-folder (->> (iterate fs/parent cwd)
                         (take-while some?)
                         (filter #(fs/directory? (fs/path % "kimun")))
                         first)
        top (when-not with-folder
              (let [r (try (gitport/repo-root cwd)
                           (catch Exception _ nil))]
                (when r (fs/real-path r))))]
    (str (or with-folder top cwd))))
