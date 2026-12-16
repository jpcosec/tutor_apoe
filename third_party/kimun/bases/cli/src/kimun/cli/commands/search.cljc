(ns kimun.cli.commands.search
  "The `kimun search` command: ranked lexical search over the graph's terms
   (the SDK `(search-terms query {:k n :class c})`, K6). `kimun search QUERY… [--k N]
   [--class C]` — the query is every positional joined with spaces. Unlike
   `grep` (file text) this searches terms and their propositions, so an agent
   asks `(search-terms \"datalevin compact\")` instead of guessing an exact id
   for `about`. Read-only; takes the same live session `eval` takes."
  (:require [babashka.fs :as fs]
            [clj-yaml.core :as yaml]
            [clojure.string :as str]
            [kimun.cli.args :as args]
            [kimun.out.interface.out :as out]
            [kimun.ops.interface.stores :as ops-stores]))

(defn- positive-int
  "`raw` as a positive integer, or a `:cli/usage` error naming `--k`."
  [raw]
  (let [n (cond
            (nil? raw) nil
            (integer? raw) (long raw)
            (string? raw) (try (Long/parseLong (str/trim raw)) (catch Exception _ nil)))]
    (when (and (some? raw) (not (and n (pos? n))))
      (args/usage! "search" nil "invalid --k: expected a positive integer"
                   {:option :k :value raw}))
    n))

(defn- eval-cmd
  "`kimun search --eval FILE [--k N] [--class C]`: reads the YAML question set
   (`questions: [{id, question, expected_atom_ids, expected_tags}]`) and
   answers the SDK `(search-eval questions opts)`."
  [file opts cwd]
  (let [path (if (fs/absolute? file) file (str (fs/path (or cwd ".") file)))
        _ (when-not (fs/regular-file? path)
            (args/usage! "search" nil (str "no question file " file) {:option :eval :value file}))
        data (yaml/parse-string (slurp path) :keywords false)
        ;; plain maps/vectors: the YAML parser's ordered maps do not survive as an S-expression
        questions (mapv (fn [q] (into {} (map (fn [[k v]] [(str k) (if (sequential? v) (vec v) v)])) q))
                        (get data "questions"))
        k (positive-int (:k opts))
        klass (when (string? (:class opts)) (let [c (str/trim (:class opts))] (when-not (str/blank? c) c)))
        o (cond-> {} k (assoc :k k) klass (assoc :class klass))
        [res] (ops-stores/eval-ro cwd (list 'search-eval questions o))]
    (out/ok "search eval" {:data (assoc res :file file :options o)})))

(defn dispatch
  "Runs `kimun search QUERY… [--k N] [--class C]`: `sub` is the first query
   word, `args` the rest; the query is all of them joined by spaces. With
   `--eval FILE` it evaluates the search against that question set instead."
  [sub args opts {:keys [cwd]}]
  (if (string? (:eval opts))
    (eval-cmd (:eval opts) opts cwd)
  (let [query (str/trim (str/join " " (remove nil? (cons sub args))))]
    (when (str/blank? query)
      (args/usage! "search" sub "`kimun search` needs a QUERY" {:args (vec args)}))
    (let [k (positive-int (:k opts))
          klass (when (string? (:class opts))
                  (let [c (str/trim (:class opts))]
                    (when-not (str/blank? c) c)))
          o (cond-> {} k (assoc :k k) klass (assoc :class klass))
          sexpr (if (seq o) (list 'search-terms query o) (list 'search-terms query))
          [hits] (ops-stores/eval-ro cwd sexpr)]
      (out/ok "search" {:data {:query query
                                :hits (vec hits)
                                :options o}})))))
