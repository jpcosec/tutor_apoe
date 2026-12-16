(ns kimun.pkg.governance
  "Static verification of declarative `:governance` requirements in `pkg.edn`:
   per-ring Clojure AST form checks, `ns`/`defn` docstrings, forbidden source
   patterns across `:scan-paths`, and Lean 4 toolchain/module/zero-`sorry` checks."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.tools.reader :as r]
            [clojure.tools.reader.reader-types :as rt]))

(def ^:private ring-forbidden-heads
  "Ring number -> set of unqualified form heads forbidden in that ring."
  {1 #{'reading 'def-plugin 'def-command 'def-view 'def-projection
       'atom 'ref 'agent 'volatile! 'spit 'slurp}
   2 #{'reading 'def-plugin 'def-command}
   3 #{'def-plugin 'def-command}
   4 #{}})

(def ^:private ignored-dir-names
  "Directory names skipped when scanning `:scan-paths` for forbidden patterns."
  #{"node_modules" "dist" ".git" ".lake" "__pycache__" ".pytest_cache" "target"})

(def ^:private scannable-extensions
  "File extensions inspected when checking `:forbid-patterns`."
  #{"clj" "cljc" "cljs" "edn" "ts" "tsx" "js" "jsx" "css" "html" "md" "py" "lean"})

(defn- read-clj-forms
  "Reads all top-level Clojure forms from `file-path` without evaluation."
  [file-path]
  (let [rdr (rt/indexing-push-back-reader (slurp (str file-path)))]
    (loop [acc []]
      (let [form (r/read {:read-cond :allow :features #{:clj} :eof ::eof} rdr)]
        (if (= form ::eof)
          acc
          (recur (conj acc form)))))))

(defn- resolve-manifest-dirs
  "Returns `{:manifest-dir p :repo-dir p :entry-abs p}` for manifest `m`."
  [root {:keys [manifest-path entry]}]
  (let [root-path (when root (fs/absolutize (fs/path (str root))))
        mpath (when manifest-path
                (let [raw (fs/path (str manifest-path))]
                  (fs/normalize (if (fs/absolute? raw)
                                  raw
                                  (fs/path (or root-path (fs/absolutize ".")) raw)))))
        manifest-dir (if mpath (fs/parent mpath) root-path)
        repo-dir (loop [cur manifest-dir
                        steps 0]
                   (cond
                     (or (nil? cur) (>= steps 5)) manifest-dir
                     (= "packages" (str (fs/file-name cur))) (or (fs/parent cur) manifest-dir)
                     :else (recur (fs/parent cur) (inc steps))))
        entry-abs (when entry
                    (let [cand-m (when manifest-dir (fs/path manifest-dir entry))
                          cand-r (when root-path (fs/path root-path entry))]
                      (first (filter fs/regular-file? [cand-m cand-r]))))]
    {:manifest-dir manifest-dir
     :repo-dir repo-dir
     :entry-abs entry-abs}))

(defn- resolve-rel-target
  "Resolves relative path `rel` against `manifest-dir`, then `repo-dir`, then `root`."
  [manifest-dir repo-dir root rel]
  (let [cands (cond-> []
                manifest-dir (conj (fs/path manifest-dir rel))
                repo-dir (conj (fs/path repo-dir rel))
                root (conj (fs/path (str root) rel)))]
    (or (first (filter fs/exists? cands))
        (first cands))))

(defn- head-unqualified
  "Returns unqualified symbol for a list head symbol, or nil."
  [form]
  (when (and (seq? form) (symbol? (first form)))
    (symbol (name (first form)))))

(defn- lint-rings-in-forms
  "Checks per-ring forbidden form heads across all AST expressions in `forms`."
  [pkg ring entry-label forms]
  (let [forbidden (get ring-forbidden-heads ring #{})]
    (if (empty? forbidden)
      []
      (->> forms
           (mapcat #(tree-seq coll? seq %))
           (keep (fn [node]
                   (when-let [h (head-unqualified node)]
                     (when (contains? forbidden h)
                       {:code :pkg/ring-forbidden-form
                        :pkg pkg
                        :ring ring
                        :entry entry-label
                        :form (str h)
                        :line (:line (meta node))
                        :message (str "Ring " ring " package " pkg " forbids form `" h "` in " entry-label)}))))
           vec))))

(defn- ns-has-docstring?
  "True when `(ns ...)` carries a string docstring or `:doc` metadata."
  [form]
  (let [sym (second form)
        third (nth form 2 nil)]
    (or (string? third)
        (string? (:doc (meta sym)))
        (and (map? third) (string? (:doc third))))))

(defn- defn-has-docstring?
  "True when public `(defn ...)` carries a string docstring."
  [form]
  (let [sym (second form)
        third (nth form 2 nil)]
    (or (string? third)
        (string? (:doc (meta sym))))))

(defn- lint-docstrings-in-forms
  "Checks that `(ns ...)` and every public `(defn ...)` in `forms` has a docstring."
  [pkg entry-label forms]
  (let [ns-forms (filter #(= 'ns (head-unqualified %)) forms)
        missing-ns (for [nf ns-forms
                         :when (not (ns-has-docstring? nf))]
                     {:code :pkg/missing-docstring
                      :pkg pkg
                      :entry entry-label
                      :symbol (str (second nf))
                      :message (str "missing namespace docstring in `(ns " (second nf) ")` (" entry-label ")")})
        missing-defn (for [df forms
                           :when (= 'defn (head-unqualified df))
                           :let [sym (second df)]
                           :when (and (symbol? sym)
                                      (not (:private (meta sym)))
                                      (not (str/starts-with? (name sym) "-"))
                                      (not (defn-has-docstring? df)))]
                       {:code :pkg/missing-docstring
                        :pkg pkg
                        :entry entry-label
                        :symbol (str sym)
                        :line (:line (meta df))
                        :message (str "missing docstring on public `(defn " sym ")` in " entry-label)})]
    (vec (concat missing-ns missing-defn))))

(defn- collect-scan-files
  "Collects scannable source files for `:scan-paths` plus optional `entry-abs`."
  [manifest-dir repo-dir root entry-abs scan-paths]
  (let [walk-dir
        (fn walk-dir [p]
          (cond
            (nil? p) []
            (fs/regular-file? p) [p]
            (fs/directory? p)
            (mapcat (fn [child]
                      (let [nm (str (fs/file-name child))]
                        (cond
                          (contains? ignored-dir-names nm) []
                          (fs/directory? child) (walk-dir child)
                          (contains? scannable-extensions (str/lower-case (or (fs/extension child) ""))) [child]
                          :else [])))
                    (sort-by str (fs/list-dir p)))
            :else []))]
    (->> (concat (when (and entry-abs (fs/regular-file? entry-abs)) [entry-abs])
                 (mapcat (fn [rel]
                           (->> [manifest-dir repo-dir root]
                                (keep #(when % (fs/path (str %) rel)))
                                (filter fs/exists?)
                                (map #(fs/normalize (fs/absolutize %)))
                                distinct
                                (mapcat walk-dir)))
                         scan-paths))
         (map #(fs/normalize (fs/absolutize %)))
         distinct
         vec)))

(defn- check-forbid-patterns
  "Scans package files and `:scan-paths` for regexes listed in `:forbid-patterns`."
  [pkg manifest-dir repo-dir root entry-abs lint-cfg]
  (let [patterns (:forbid-patterns lint-cfg)]
    (if (empty? patterns)
      []
      (let [compiled (mapv (fn [p] [p (re-pattern p)]) patterns)
            files (collect-scan-files manifest-dir repo-dir root entry-abs (:scan-paths lint-cfg))]
        (vec
         (for [f files
               :let [txt (slurp (str f))]
               [pat re] compiled
               :when (re-find re txt)]
           {:code :pkg/forbidden-pattern
            :pkg pkg
            :file (str f)
            :pattern pat
            :message (str "forbidden pattern `" pat "` matched in " (fs/file-name f))}))))))

(defn- strip-lean-comments
  "Strips `--` line comments and `/- ... -/` block comments from Lean source."
  [txt]
  (-> txt
      (str/replace #"(?s)/-.*?-/" " ")
      (str/replace #"(?m)--.*$" "")))

(defn- check-lean-static
  "Validates static Lean 4 project files, module existence, and zero `sorry`/`axiom`."
  [pkg manifest-dir repo-dir root lean-cfg]
  (if-not (true? (:required? lean-cfg))
    {:findings [] :lean-project nil}
    (let [proj-dir (resolve-rel-target manifest-dir repo-dir root (:project lean-cfg))
          toolchain (when proj-dir (fs/path proj-dir "lean-toolchain"))
          lake-toml (when proj-dir (fs/path proj-dir "lakefile.toml"))
          lake-lean (when proj-dir (fs/path proj-dir "lakefile.lean"))
          has-proj? (and proj-dir (fs/directory? proj-dir)
                         (fs/regular-file? toolchain)
                         (or (fs/regular-file? lake-toml) (fs/regular-file? lake-lean)))]
      (if-not has-proj?
        {:findings [{:code :pkg/lean-missing
                     :pkg pkg
                     :project (str proj-dir)
                     :message (str "package " pkg " requires Lean 4 project at `" (:project lean-cfg) "` (needs lean-toolchain + lakefile)")}]
         :lean-project nil}
        (let [mod-findings
              (vec
               (for [mod-rel (:modules lean-cfg)
                     :let [mod-path (fs/path proj-dir mod-rel)]
                     finding
                     (if-not (fs/regular-file? mod-path)
                       [{:code :pkg/lean-missing
                         :pkg pkg
                         :module mod-rel
                         :message (str "missing required Lean module `" mod-rel "` for " pkg)}]
                       (let [clean (strip-lean-comments (slurp (str mod-path)))]
                         (cond-> []
                           (re-find #"\bsorry\b" clean)
                           (conj {:code :pkg/lean-sorry
                                  :pkg pkg
                                  :module mod-rel
                                  :message (str "Lean proof module `" mod-rel "` contains `sorry`")})
                           (re-find #"(?m)^\s*axiom\b" clean)
                           (conj {:code :pkg/lean-sorry
                                  :pkg pkg
                                  :module mod-rel
                                  :message (str "Lean proof module `" mod-rel "` declares forbidden `axiom`")}))))]
                 finding))]
          {:findings mod-findings
           :lean-project {:pkg pkg :project-dir (str (fs/normalize (fs/absolutize proj-dir)))}})))))

(defn verify-governance
  "Verifies `:governance` lint and static Lean requirements across `manifests`.
   Returns `{:findings [...] :lean-projects [...]}`."
  [root manifests]
  (let [results
        (for [m manifests
              :let [gov (:governance m)]
              :when (map? gov)
              :let [pkg (:id m)
                    ring (:ring m)
                    {:keys [manifest-dir repo-dir entry-abs]} (resolve-manifest-dirs root m)
                    lint-cfg (:lint gov)
                    entry-label (or (:entry m) (str pkg))
                    ast-res (when (and (map? lint-cfg)
                                       (or (:rings? lint-cfg) (:docstrings? lint-cfg))
                                       entry-abs)
                              (try
                                {:forms (read-clj-forms entry-abs)}
                                (catch Throwable ex
                                  {:parse-error (or (.getMessage ex) (str ex))})))
                    ast-findings (cond
                                   (:parse-error ast-res)
                                   [{:code :pkg/lint-parse-error
                                     :pkg pkg
                                     :entry entry-label
                                     :message (str "failed to parse " entry-label ": " (:parse-error ast-res))}]

                                   (:forms ast-res)
                                   (concat
                                    (when (:rings? lint-cfg)
                                      (lint-rings-in-forms pkg ring entry-label (:forms ast-res)))
                                    (when (:docstrings? lint-cfg)
                                      (lint-docstrings-in-forms pkg entry-label (:forms ast-res))))

                                   :else [])
                    pat-findings (when (map? lint-cfg)
                                   (check-forbid-patterns pkg manifest-dir repo-dir root entry-abs lint-cfg))
                    lean-res (check-lean-static pkg manifest-dir repo-dir root (:lean gov))]]
          {:findings (concat ast-findings pat-findings (:findings lean-res))
           :lean-project (:lean-project lean-res)})]
    {:findings (vec (mapcat :findings results))
     :lean-projects (->> (keep :lean-project results)
                         (reduce (fn [acc {:keys [project-dir] :as item}]
                                   (if (some #(= project-dir (:project-dir %)) acc)
                                     acc
                                     (conj acc item)))
                                 []))}))
