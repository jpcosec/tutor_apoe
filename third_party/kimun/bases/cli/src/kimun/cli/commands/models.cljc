(ns kimun.cli.commands.models
  "The `kimun models` command group: `list` (the projections a project declares) and
   `show NAME` (the rules of one: class, shape, template and the fields it reads).
   Read-only, over the declarations of the project in `kimun/*.clj`."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kimun.cli.args :as cli-args]
            [kimun.out.interface.out :as out]
            [kimun.base.interface.err :as err]
            [kimun.ops.interface.activity :as activity]
            [kimun.ops.interface.stores :as ops-stores]))

(defn- summary-of
  "What `models list` says of projection `p`: its name, class and shape, and the fields its
   spec declares."
  [p]
  (let [spec (:spec p)]
    {:name (:name p)
     :class (get spec :class)
     :shape (get spec :shape)
     :fields (vec (sort (map (comp name :key val) (get spec :fields))))}))

(defn list-cmd
  "`models list [--counts]`: every `(def-projection …)` of the project, by name, with its class,
   its shape and the fields it reads; `--counts` adds how many documents it links, reads and
   cannot read, which costs reading them all (16 s against 5 s on this repo, 2026-12-14)."
  [args opts {:keys [cwd]}]
  (when (seq args)
    (cli-args/usage! "models" "list" "`models list` takes no arguments" {:args (vec args)}))
  (let [[ps] (ops-stores/eval-ro cwd '(vec (projections)))
        [counts] (if (:counts opts)
                   (ops-stores/eval-ro cwd '(->> (projection-report) :per-projection))
                   [nil])
        by-name (into {} (map (juxt (comp str :projection) identity) counts))
        rows (->> ps
                  (map (fn [p]
                         (let [c (get by-name (str (:name p)))]
                           (cond-> (summary-of p)
                             c (assoc :documents (:files c) :read (:read c) :unreadable (:unreadable c))))))
                  (sort-by (comp str :name)) vec)]
    (out/ok "models list"
            {:data (cond-> {:count (count rows) :models rows}
                     (:counts opts) (assoc :counts true))})))

(defn show-cmd
  "`models show NAME`: the rules of projection NAME — class, shape, its template, its fields and
   what a round trip may not keep — or `models/unknown` (1) when the project declares none
   with that name."
  [args _opts {:keys [cwd]}]
  (let [name (first args)
        _ (when (next args)
            (cli-args/usage! "models" "show" "`models show` takes exactly one model name"
                             {:args (vec args)}))
        _ (when-not (and (string? name) (not (str/blank? (str/trim name))))
            (cli-args/usage! "models" "show" "`models show` needs the projection name" {:args (vec args)}))
        name (str/trim name)
        [ps] (ops-stores/eval-ro cwd '(vec (projections)))
        names (mapv (comp str :name) ps)
        found (first (filter #(= name (str (:name %))) ps))]
    (if-not found
      (out/failure :models/unknown
                   (str "the project declares no projection named " (pr-str name))
                   {:projection name :known (vec (sort names))} 1)
      (let [[rules] (ops-stores/eval-ro cwd (list 'projection-rules name))]
        (out/ok "models show"
                {:data (assoc rules :template (get-in found [:spec :template]))})))))

(defn- map-end
  "Index of the `}` that closes the map opened at `start` in `text`, honouring strings (with
   `\\` escapes) and `;` comments; nil when it does not close."
  [text start]
  (loop [i (inc start)
         depth 1
         in-string? false]
    (when (< i (count text))
      (let [c (.charAt ^String text i)]
        (cond
          in-string?
          (cond (= c \\) (recur (+ i 2) depth true)
                (= c \") (recur (inc i) depth false)
                :else (recur (inc i) depth true))

          (= c \") (recur (inc i) depth true)
          (= c \;) (recur (let [nl (str/index-of text "\n" i)]
                            (if nl (inc nl) (count text)))
                          depth false)
          (= c \{) (recur (inc i) (inc depth) false)
          (= c \}) (if (= depth 1) i (recur (inc i) (dec depth) false))
          :else (recur (inc i) depth false))))))

(defn- fields-map
  "`{:start :end :indent}` of the `:fields {…}` map of the form that starts at `line` of `text`, or nil
   when that form has none: where a field entry goes and how it is indented."
  [text line]
  (let [lines (vec (str/split-lines text))
        offset (reduce + (map #(inc (count %)) (take (dec line) lines)))
        kw (str/index-of text ":fields" (or offset 0))
        open (when kw (str/index-of text "{" kw))
        end (when open (map-end text open))]
    (when (and open end)
      (let [line-start (or (str/last-index-of text "\n" open) -1)
            before (subs text (inc line-start) open)]
        {:start open
         :end end
         :indent (if (re-matches #"\s*" before) (str before "  ") "  ")}))))

(def ^:private placements
  "Where a projection field is read from."
  {"frontmatter" :frontmatter "title" :title "section" :section})

(defn- field-entry
  "One `:fields` entry, indented with `indent`, for `term`."
  [indent term placement k title]
  (str indent term " {:key " (pr-str k) " :placement " placement
       (when (= :section placement) (str " :title " (pr-str title)))
       "}\n"))

(defn add-field-cmd
  "`models add-field NAME TERM --key K --placement frontmatter|title|section [--title T]`: makes
   the projection NAME read the field TERM, appending the entry to its `:fields` map. The field
   must already be in the model's shape (`sh:path`): the shape owns the constraint, so adding one
   there is a separate edit, and the write is rolled back with what the reader said when the
   model stops reading. A model that already reads it, or a section without `--title`, is
   `cli/usage`."
  [args opts {:keys [cwd]}]
  (let [[model term & more] args
        _ (when (or more (nil? model) (nil? term))
            (cli-args/usage! "models" "add-field"
                             "`models add-field NAME TERM` needs a model and a field term"
                             {:args (vec args)}))
        model (str/trim (str model))
        ;; a term is a name; writing it as a Clojure keyword (`:desk/goal`) names the same one
        term (str/replace (str/trim (str term)) #"^:" "")
        placement (get placements (str (:placement opts)))
        _ (when-not placement
            (cli-args/usage! "models" "add-field"
                             "`models add-field` needs --placement frontmatter|title|section" {}))
        k (let [v (:key opts)] (when (and (string? v) (seq (str/trim v))) (str/trim v)))
        _ (when-not k
            (cli-args/usage! "models" "add-field"
                             "`models add-field` needs --key K: the key the field is read from" {}))
        title (let [v (:title opts)] (when (and (string? v) (seq (str/trim v))) (str/trim v)))
        _ (when (and (= :section placement) (not title))
            (cli-args/usage! "models" "add-field"
                             "a section field needs --title T: the title of its section" {}))
        ;; `--title` with another placement does nothing: saying so beats ignoring it
        _ (when (and title (not= :section placement))
            (cli-args/usage! "models" "add-field"
                             (str "--title names a section; a field read from " (name placement)
                                  " does not take one")
                             {:placement (name placement) :title title}))
        [ps] (ops-stores/eval-ro cwd '(vec (projections)))
        found (first (filter #(= model (str (:name %))) ps))]
    (if-not found
      (out/failure :models/unknown
                   (str "the project declares no projection named " (pr-str model))
                   {:model model :known (vec (sort (map (comp str :name) ps)))} 1)
      (let [[rules] (ops-stores/eval-ro cwd (list 'projection-rules model))]
        (if (some #(= term (str (:path %))) (:rules rules))
          (cli-args/usage! "models" "add-field"
                           (str "the model `" model "` already reads `" term "`")
                           {:model model :field term})
          (let [file (str (get-in found [:at :file]))
                abs (fs/path cwd file)
                text (slurp (str abs))
                fm (fields-map text (get-in found [:at :line]))]
            (if-not fm
              (cli-args/usage! "models" "add-field"
                               (str "the projection `" model "` has no `:fields` map to add to")
                               {:model model})
              (let [edited (str (subs text 0 (:end fm))
                                (field-entry (:indent fm) term placement k title)
                                (subs text (:end fm)))
                    res (try {:ok (activity/record-write!
                                   cwd [{:path file :content edited}]
                                   {:op :models/add-field
                                    :actor (str (or (:by opts) "kimun-cli"))
                                    :validate (fn []
                                                (let [check (try (ops-stores/eval-ro cwd '(vec (projections)))
                                                                 (catch clojure.lang.ExceptionInfo e e))]
                                                  (when (instance? Throwable check)
                                                    (throw check))))})}
                             (catch clojure.lang.ExceptionInfo e {:error e}))]
                (if-let [check (:error res)]
                  (out/failure (or (:type (ex-data check)) "models/invalid")
                               (str "the field was not added, the model stays as it was: "
                                    (or (ex-message check) "the project stopped reading"))
                               {:model model :field term :file file} 3)
                  (out/ok "models add-field"
                          {:data {:root (str cwd) :file file :model model :field term
                                  :placement (name placement) :key k :title title
                                  :added true :activity (:activity (:ok res))}}))))))))))

(defn- entry-range
  "`{:start :end}` of the `:fields` entry of `term` inside the map `{:start :end}` in
   `text`, or nil when the map does not list it: from the beginning of its line to the closing
   brace of its value, so taking it out leaves the rest of the map as it was."
  [text {:keys [start end]} term]
  (let [i (str/index-of text term start)]
    (when (and i (< i end)
               (some? (re-find #"^[ \t]*\{" (subs text (+ i (count term))
                                                   (min (count text) (+ i (count term) 8))))))
      (let [open (str/index-of text "{" i)
            close (when (and open (> open i) (< open end)) (map-end text open))]
        (when close
          {:start (inc (or (str/last-index-of text "\n" i) -1))
           :end (inc close)})))))

(defn- shape-names
  "How many shape violations the reader reports over `prefix` documents, or 0 when the shapes
   cannot be checked (no python engine): the comparison that tells whether removing a field left
   a shape with nothing to read it."
  [cwd prefix]
  (try (count (:value (ops-stores/eval-ro
                       cwd
                       (list '-> (list 'validate-shapes) :results
                             (list 'filter (list 'fn '[(quote r)]
                                                 (list 'clojure.string/includes?
                                                       (list 'str (list 'get 'r :focus)) prefix)))
                             (list 'count)))))
       (catch Throwable _ 0)))

(defn remove-field-cmd
  "`models remove-field NAME TERM`: stops the projection NAME from reading the field TERM, taking
   its entry out of the `:fields` map. The shape keeps the property — what changes is what the
   model reads —, and the write is rolled back, with the reason, when the project stops reading or
   when a shape is left with nothing to read that field (its `minCount` can no longer be met). A
   model that does not read TERM is `cli/usage`."
  [args opts {:keys [cwd]}]
  (let [[model term & more] args
        _ (when (or more (nil? model) (nil? term))
            (cli-args/usage! "models" "remove-field"
                             "`models remove-field NAME TERM` needs a model and a field term"
                             {:args (vec args)}))
        model (str/trim (str model))
        ;; a term is a name; writing it as a Clojure keyword (`:desk/goal`) names the same one
        term (str/replace (str/trim (str term)) #"^:" "")
        [ps] (ops-stores/eval-ro cwd '(vec (projections)))
        found (first (filter #(= model (str (:name %))) ps))]
    (if-not found
      (out/failure :models/unknown
                   (str "the project declares no projection named " (pr-str model))
                   {:model model :known (vec (sort (map (comp str :name) ps)))} 1)
      (let [[rules] (ops-stores/eval-ro cwd (list 'projection-rules model))]
        (if-not (some #(= term (str (:path %))) (:rules rules))
          (cli-args/usage! "models" "remove-field"
                           (str "the model `" model "` does not read `" term "`")
                           {:model model :field term})
          (let [file (str (get-in found [:at :file]))
                abs (fs/path cwd file)
                text (slurp (str abs))
                fm (fields-map text (get-in found [:at :line]))
                range (when fm (entry-range text fm term))]
            (if-not range
              (cli-args/usage! "models" "remove-field"
                               (str "`" term "` is read but not written as an entry of the `:fields` map")
                               {:model model :field term})
              (let [prefix (str (get-in found [:spec :class]))
                    before (shape-names cwd prefix)
                    edited (str (subs text 0 (:start range)) (subs text (:end range)))
                    res (try {:ok (activity/record-write!
                                   cwd [{:path file :content edited}]
                                   {:op :models/remove-field
                                    :actor (str (or (:by opts) "kimun-cli"))
                                    :validate (fn []
                                                (let [check (try (ops-stores/eval-ro cwd '(vec (projections)))
                                                                 (catch clojure.lang.ExceptionInfo e e))]
                                                  (when (instance? Throwable check)
                                                    (throw check))
                                                  (when (> (shape-names cwd prefix) before)
                                                    (err/raise :models/shape
                                                               "a shape needs it and no other projection reads it"
                                                               {:model model :field term}))))})}
                             (catch clojure.lang.ExceptionInfo e {:error e}))
                    check (:error res)]
                (if check
                  (out/failure (or (:type (ex-data check)) "models/invalid")
                                   (str "the field was not removed, the model stays as it was: "
                                        (if (instance? Throwable check)
                                          (or (ex-message check) "the project stopped reading")
                                          "a shape needs it and no other projection reads it"))
                                   {:model model :field term :file file} 3)
                  (out/ok "models remove-field"
                          {:data {:root (str cwd) :file file :model model :field term
                                  :removed true :activity (:activity (:ok res))}}))))))))))

(defn check-cmd
  "`models check [NAME]`: reads the documents the declared models link and says whether each one
   round-trips (`projection-report`). A document whose extraction or render loses something is
   `models/roundtrip` (3); a shape violation is `models/shape` (3). `NAME` limits it to one model."
  [args _opts {:keys [cwd]}]
  (let [name (first args)
        _ (when (next args)
            (cli-args/usage! "models" "check" "`models check` takes at most one model name"
                             {:args (vec args)}))
        _ (when (some? name)
            (when (str/blank? (str/trim name))
              (cli-args/usage! "models" "check" "`models check` takes at most one model name" {:args (vec args)})))
        name (when (some? name) (str/trim name))
        rep (if name
              (let [[names] (ops-stores/eval-ro cwd '(vec (map (fn [p] (get p :name)) (projections))))]
                (if (some #{name} names)
                  (first (ops-stores/eval-ro cwd (list 'projection-report name)))
                  (out/failure :models/unknown
                               (str "the project declares no projection named " (pr-str name))
                               {:projection name :known (vec (sort (map str names)))} 1)))
              (first (ops-stores/eval-ro cwd '(projection-report))))
        ;; A document that only loses what its model declares as `:lost` (YAML comments, style) is
        ;; not a failure: it is a warning. One that could not be read or written is.
        broken (vec (filter :error (:roundtrips rep)))
        inexact (vec (remove :exact? (:roundtrips rep)))
        violations (vec (:violations rep))
        data (cond-> {:read (:read rep)
                     :files (:files rep)
                     :findings (vec (:findings rep))
                     :roundtrips (:roundtrips rep)
                     :violations violations}
               name (assoc :model name))]
    (cond
      (and (map? rep) (false? (:ok rep))) rep
      (seq (:findings rep))
      (out/failure :models/unreadable
                   (str (count (:findings rep)) " document(s) cannot be read under their model")
                   data 3)
      (seq violations)
      (out/failure :models/shape
                   (str (count violations) " shape violation(s) in the documents of the declared models")
                   data 3)
      (seq broken)
      (out/failure :models/roundtrip
                   (str (count broken) " document(s) cannot be read or written under their model")
                   data 3)
      :else
      (out/ok "models check"
              {:data (assoc data :exact (- (count (:roundtrips rep)) (count inexact)))
               :warnings (mapv (fn [rt] {:path (:path rt) :losses (:losses rt)}) inexact)}))))

(defn dispatch
  "Runs subcommand `sub` of `models` (`list` or `show`)."
  [sub args opts ctx]
  (case sub
    "list" (list-cmd (vec args) opts ctx)
    "show" (show-cmd (vec args) opts ctx)
    "add-field" (add-field-cmd (vec args) opts ctx)
    "remove-field" (remove-field-cmd (vec args) opts ctx)
    "check" (check-cmd (vec args) opts ctx)
    (out/failure :cli/usage
                 (str (if sub (str "unknown subcommand `models " sub "`") "missing subcommand for `models`")
                      "; expected one of: add-field, check, list, remove-field, show")
                 {:group "models" :subcommand sub :known ["add-field" "check" "list" "remove-field" "show"]}
                 6)))
