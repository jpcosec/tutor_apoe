(ns kimun.cli.commands.search
  "The `kimun search` command: ranked lexical search over the graph's terms
   (the SDK `(search-terms query {:k n :class c})`, K6). `kimun search QUERY… [--k N]
   [--class C]` — the query is every positional joined with spaces. Unlike
   `grep` (file text) this searches terms and their propositions, so an agent
   asks `(search-terms \"datalevin compact\")` instead of guessing an exact id
   for `about`. Read-only; takes the same live session `eval` takes."
  (:require [clojure.string :as str]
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

(defn dispatch
  "Runs `kimun search QUERY… [--k N] [--class C]`: `sub` is the first query
   word, `args` the rest; the query is all of them joined by spaces."
  [sub args opts {:keys [cwd]}]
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
                                :options o}}))))
