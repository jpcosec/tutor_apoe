(ns kimun.declare.declare
  "Evaluator of declaration files (docs/v2/drafts/diseno-evaluar.md, cut 1:
   read). A declaration file is real Clojure, evaluated in an isolated `sci`
   context whose only vocabulary beyond `clojure.core` is `relation`, `at`, `files`,
   `generated` and `reading`; evaluating it produces propositions `(R A B)` in a context and
   writes nothing anywhere: this namespace touches no disk, network or store.

   Entry points: `read-declarations` (one file without requires) and
   `read-project` (a set of files whose contexts require each other). The result
   is `{:context s :relations {s {:doc s}} :propositions [p …] :generated [{:path :at
   :context}]}` where a
   proposition is `{:r s :a node :b node :context s :at {:file :line} :id s}`
   (plus `:also-at` when the same proposition is written again). `:r` is
   `\"defining-context/name\"`: a relation belongs to the context that defines it,
   so `:context` is the context that WRITES the proposition and `:r` the one
   that defined the relation (they differ when it was required).

   The language of a file
   - `(ns x.y)` must be the first form; it fixes the context. Its only clause
     is `(:require c [c :as o] [c :refer [relation …]])`, with contexts of other
     files of the same set; anything else is `:declare/ns-clauses`. Only
     relations are imported, never the `def`s of the other context.
   - `(relation name \"doc\")` defines a relation; afterwards `(name A B)`
     records a proposition. Exactly two arguments; the docstring is mandatory.
   - `(at path & locator)` is `{:anchor {:path path :locator [..]}}` and
     `(files pattern)` is `{:files pattern}`: neither opens a file.
   - `(generated path recipe)` (docs/v2/drafts/diseno-generar.md) is the node
     `{:generated {:path path}}` and registers `recipe`, a function of the file, as the
     one that produces `path` (relative to the project, no `..`). Nothing is run here:
     the recipes travel in the metadata of each file result (`recipes` reads them) and
     `kimun.lib.declare.generate` runs them. The recipe is not part of the node nor of the `:id`.
   - `(reading (files pattern) reader)` (docs/v2/drafts/diseno-leer.md) registers `reader`, a
     function of one file (`fn?`), for the project files `pattern` reaches; with `:ids` as a
     third argument the `doc` of each file also carries `:ids`, plain data `{path id}` of the
     project files that declare an `id` in their frontmatter (`lib/declare/reading.cljc`). Evaluating opens no
     file and runs no reader: the readers travel in the metadata of each file result (`readers`
     reads them), the result's data has `:readings [{:pattern :at :context}]`, and
     `kimun.lib.declare.reading` runs them later through `collect`: what the relation uses inside a
     reader emit goes to the sink of that call (`*sink*`), not to the closed state of the file.
     The form returns nil.

   BARE SYMBOL versus BOUND SYMBOL, the exact rule. An argument of a relation
   form that is a symbol is a TERM (the symbol itself, dots included:
   `UI.view.dashboard`, never resolved as a class) UNLESS it is bound in the
   code, in which case it stands for its VALUE. Bound means: (1) a local of the
   enclosing code (`let`, `doseq`, `for`, `fn`/`defn` parameters; seen through
   `&env`), or (2) a var the file itself defined with `def`/`defn` (resolved in
   the sci namespace of the file's context; relation names, being macros, are not values).
   `clojure.core` and the vocabulary never bind: `name`, `type` or `first` as a
   bare symbol are terms. A bound symbol whose value is a symbol is a term; a
   string, number, keyword or boolean is a literal; a proposition is nested by
   `:id`. Arguments that are lists are evaluated and must yield a node
   (proposition, `at`, `files`) or a scalar literal; nil, functions, vectors
   and maps are rejected (`:declare/bad-node`): a map written by the user is
   never taken for a node. Vectors and maps are valid inside `(at …)` only.

   Every argument is stored as a TAGGED node, identical in EDN and JSON:
   `{:term \"UI.component\"}` (a string, not a symbol), `{:proposition id}`,
   `{:anchor …}`, `{:files …}`, or the bare scalar literal. `:r` and `:context`
   are strings. A typed literal is written with a tag and stored as a map
   (`kimun.kernel.graph.literal`): `#xsd/date \"2026-11-30\"` is `{:literal
   \"2026-11-30\" :datatype \"xsd:date\"}`, `#lang/es \"creador\"` is `{:literal
   \"creador\" :lang \"es\"}` and `#inst \"…\"` an `xsd:dateTime`; a bad form is
   `:graph/bad-literal` with `:file` and `:line`.

   A proposition used as an argument is stored inside the other as
   `{:proposition id}` and still appears in the list as its own proposition.
   `:id` is the canonical digest (`kimun.kernel.base.canon/digest`, default host) of
   `{:r :a :b :context}`; `:at` is not part of it. The same proposition written
   twice is returned once (first `:at`; later ones in `:also-at`), in order of
   evaluation.

   WHO SAID IT (docs/v2/principios.md, principle 6). Every proposition has `:how` and `:by`.
   A top-level form is `:how :declared`; its `:by` is the `:by` string of the Clojure
   metadata of the form, `^{:by \"jp\" :at \"2026-11-28T10:00:00Z\"} (explica a b)`, and nil
   without it (shown as «sin autor»). What a reader of `(reading …)` emits is
   `:how :observed` with `:by \"reading <file>:<line>\"`, the position of that `reading`. Each
   `:also-at` entry is its position plus its own `:how` and `:by`. Relations, types, type
   bindings, views, plugins and commands carry `:how :declared` and `:by` the same way. A
   `:by` that is not a string is `:declare/bad-arg`. A relation use may also say why it was
   written and which proposition it stands in for, `^{:by \"jp\" :at \"…\" :reason \"el
   párrafo se movió\" :replaces \"<id>\"} (explica a b)` (what re-anchoring writes, principle
   7): the proposition then carries `:reason` and `:replaces`; either one that is not a
   non-blank string is `:declare/bad-arg`. `type-of` reads only `:by`.

   Errors are `kimun.kernel.base.err/raise` with `:declare/*` types, always carrying
   `:file` and `:line`: `syntax`, `relation-redefined`, `no-context`, `reserved-context`,
   `ns-clauses`, `unresolved`, `arity`, `bad-relation`, `bad-node`, `bad-arg`, `bad-generated`, `bad-reading`,
   `bad-locator`
   (the shape of every `(at …)` is checked after the file evaluates, with
   `kimun.kernel.anchoring.declared/translate`), `timeout` (a file that evaluates longer than
   the `:timeout-ms` option, default `default-timeout-ms`), `eval`; of a set: `duplicate-context`,
   `unknown-context`, `require-cycle`, `unknown-relation`, `relation-conflict`,
   `generated-conflict` (one path, two different recipes). `(def-view name \"doc\" spec)`
   declares a view (docs/v2/drafts/diseno-vistas-y-grafo.md §3.3), returned under `:views`;
   a blank docstring or an invalid spec raises `:view/invalid` with `:file` and `:line`.
   `(def-hook name \"doc\" {:on #{:manual :before-write} :when [datalog] :effect
   :calculate|:reject :scope :calculate|:write-inside :run (fn [ctx] ...)})` declares a
   hook (docs/v2/principios.md, Acción), returned under `:hooks` without its `:run`; a
   blank docstring or an invalid spec raises `:declare/bad-hook`."
  (:require [clojure.string :as str]
            [sci.core :as sci]
            [kimun.anchoring.interface.declared :as declared-anchors]
            [kimun.languages.interface.languages :as languages]
            [kimun.ports.interface.default :as host-default]
            [kimun.base.interface.canon :as canon]
            [kimun.graph.interface.db :as kdb]
            [kimun.graph.interface.literal :as literal]
            [kimun.base.interface.err :as err]
            [kimun.graph.interface.types :as types]
            [kimun.declare.gate :as gate]
            [kimun.declare.resolve :as resolve]))

(defn- fail
  "Raises the declared error `type` with `msg`, `line` and extra `data`."
  [type msg line data]
  (err/raise type msg (assoc data :line line)))

(defn- proposition? [v] (boolean (and (map? v) (::proposition (meta v)))))

(defn- node? [v] (boolean (and (map? v) (::node (meta v)))))

(def ^:private iri-keys
  "Exact key set of an evaluated `#iri` term node."
  #{:term :iri})

(defn- iri-node?
  "True when `v` is an evaluated `#iri` map `{:term iri :iri true}`."
  [v]
  (and (map? v) (= iri-keys (set (keys v))) (true? (:iri v)) (string? (:term v))))

(defn- node-of
  "The tagged stored form of the evaluated argument `v` (line `line`, relation `r`)."
  [r line v]
  (cond
    (symbol? v) (let [s (str v)]
                  (if (and (nil? (namespace v)) (str/starts-with? s "prop:") (< 5 (count s)))
                    {:proposition (subs s 5)}
                    {:term s}))
    (proposition? v) {:proposition (:id v)}
    (iri-node? v) (literal/check-iri (:term v))
    (node? v) (with-meta v nil)
    (vector? v) (mapv #(node-of r line %) v)
    (or (string? v) (number? v) (keyword? v) (boolean? v)) v
    (literal/typed? v) (literal/check (with-meta v nil))
    :else (fail :declare/bad-node
                (str "`" r "`: an argument must be a term, a scalar literal (string, number, keyword, boolean), a typed literal (#xsd/<type> \"form\", #lang/<tag> \"text\", #inst \"…\", #typed [\"…\" \"<IRI>\"]), #iri \"<IRI>\", a vector of nodes, a proposition, (at …) or (files …); got " (pr-str v))
                line {:relation r})))

(def ^:dynamic *observer*
  "Inside `collect`, the `:by` of what a reader emits: `\"reading <file>:<line>\"`."
  nil)

(defn- form-by
  "The author `:by` of the metadata of top-level `form` (line `line`): a string or nil;
   anything else is `:declare/bad-arg`."
  [form line]
  (let [by (:by (meta form))]
    (when-not (or (nil? by) (string? by))
      (fail :declare/bad-arg (str "the :by of a declaration must be a string (its author), got " (pr-str by)) line {:by (pr-str by)}))
    by))

(defn- form-note
  "`{:reason s :replaces id}` (the keys present) of the metadata of top-level `form` (line
   `line`), or nil: why it was written and the `:id` of the proposition it stands in for
   (principle 7: re-anchoring says why and which anchor relation it replaces). Each must be
   a non-blank string; anything else is `:declare/bad-arg`."
  [form line]
  (let [m (select-keys (meta form) [:reason :replaces])]
    (doseq [[k v] m]
      (when-not (and (string? v) (not (str/blank? v)))
        (fail :declare/bad-arg (str "the " k " of a declaration must be a non-blank string, got " (pr-str v)) line {k (pr-str v)})))
    (not-empty m)))

(def ^:dynamic *sink*
  "When bound to an atom `{:props [] :index {}}`, the propositions a relation use emits go there
   and not to the state of the file (readers run AFTER the file finished evaluating:
   `docs/v2/drafts/diseno-leer.md`); see `collect`."
  nil)

(defn- relation-entry
  "Finds the declaration metadata (`{:kind …}`) of relation string `r-str` in `st`."
  [st r-str]
  (let [s @st
        ctx (str (:context s))]
    (cond
      (contains? gate/builtin-relations r-str) {:kind :property}
      (get-in s [:imported-kinds r-str]) {:kind (get-in s [:imported-kinds r-str])}
      (and (str/starts-with? r-str (str ctx "/"))
           (get-in s [:relations (subs r-str (inc (count ctx)))]))
      (get-in s [:relations (subs r-str (inc (count ctx)))])
      :else (get-in s [:relations r-str]))))

(defn- check-rab!
  "Enforces R/A/B on relation `r-str` and normalized object `b'` using known
   relation `:kind` entries on `st`."
  [st r-str line b']
  (let [rel (relation-entry st (str r-str))]
    (when-not rel
      (fail :graph/undeclared-relation
            (str "undeclared relation `" r-str "`")
            line {:relation (str r-str)}))
    (let [k (or (:kind rel) :property)
          b-kind (types/node-kind b')]
      (case k
        :object
        (when (= :literal b-kind)
          (fail :graph/bad-object-kind
                (str "relation `" r-str "` is :object and requires a non-literal object, got " (pr-str b'))
                line {:relation (str r-str) :kind k :object b' :object-kind b-kind}))
        (:datatype :annotation)
        (when (not= :literal b-kind)
          (fail :graph/bad-object-kind
                (str "relation `" r-str "` is " k " and requires a literal object, got " (pr-str b'))
                line {:relation (str r-str) :kind k :object b' :object-kind b-kind}))
        :property nil))))

(defn- emit-nodes!
  "Registers and returns a proposition `(r a' b')` whose node arguments `a'` and
   `b'` are already in tagged canonical node form, said by `by`: `:declared` (or
   the namespace's `:how`, e.g. `:observed`), or `:observed` by `*observer*` when
   it goes to a `collect` sink. Enforces R/A/B on `r` and `b'`. A declared one
   carries the `:reason` and `:replaces` of its form (`note`, not part of `:id`)."
  ([st r line a' b' by] (emit-nodes! st r line a' b' by nil))
  ([st r line a' b' by note]
  (let [{:keys [context file host ns-how ns-by]} @st
        _ (check-rab! st r line b')
        tgt (or *sink* st)
        [how by] (if *sink*
                   [:observed *observer*]
                   [(or ns-how :declared) (or by ns-by)])
        id (try (canon/digest host {:r (str r) :a a' :b b' :context (str context)})
                (catch clojure.lang.ExceptionInfo e
                  (fail :declare/bad-node (str "`" r "`: cannot be hashed: " (ex-message e)) line {:relation r})))
        at {:file file :line line}]
    (if-let [i (get-in @tgt [:index id])]
      (do (swap! tgt update-in [:props i :also-at] (fnil conj []) (assoc at :how how :by by))
          (nth (:props @tgt) i))
      (let [p (with-meta (cond-> {:r (str r) :a a' :b b' :context (str context) :at at :id id :how how :by by}
                           (and note (not *sink*)) (merge note))
                {::proposition true})]
        (swap! tgt (fn [s] (-> s (update :props conj p) (assoc-in [:index id] (count (:props s))))))
        p)))))

(defn- emit!
  "Builds, registers and returns the proposition `(r a b)` (values already
   evaluated). The context, file and hasher come from the atom `st` of this
   evaluation; the proposition is registered in `st` or, inside `collect`, in its sink."
  [st r line a b by note]
  (emit-nodes! st r line (node-of r line a) (node-of r line b) by note))

(defn- st-scope
  "O(1) lookup of current lexical scope on `st`."
  [s]
  (or (:scope s)
      (resolve/build-scope {:context (:context s)
                            :local (into #{} (keys (:relations s)))
                            :local-types (into #{} (map str) (keys (:types s)))
                            :refer (:referred s)
                            :aliases (:aliases s)
                            :active-canon (:active-canon s)})))

(defn- resolve-opts
  "Builds option map passed to `kimun.lib.declare.resolve/{arg-form,name-arg-form,expand-shape-val}`."
  [s resolve-scope?]
  {:context-sym (:context s)
   :referred-helpers (:referred-helpers s)
   :reserved-syms gate/vocabulary-symbols
   :aliases (or (:shape-aliases s) (:aliases s))
   :scope (st-scope s)
   :resolve-scope? resolve-scope?})

(defn- expand
  "Macro body of a relation use: checks arity and returns the form that emits."
  [st r form env args resolver]
  (let [line (or (:line (meta form)) 0)
        opts (resolve-opts @st false)]
    (when (not= 2 (count args))
      (fail :declare/arity (str "relation `" r "` takes exactly two arguments (A and B), got " (count args)) line {:relation r :arity (count args)}))
    (list 'kimun.declare.impl/emit (list 'quote r) line (mapv #(resolve/arg-form opts env resolver %) args) st (form-by form line) (form-note form line))))

(defn- expand-assert-prop
  "Macro body of `(assert-prop r a b)` (accepts an explicit qualified relation symbol)."
  [st form env args resolver]
  (let [line (or (:line (meta form)) 0)
        opts (resolve-opts @st false)]
    (when (not= 3 (count args))
      (fail :declare/arity (str "`assert-prop` takes 3 arguments (r a b), got " (count args)) line {:arity (count args)}))
    (let [[r a b] args
          r-sym (cond
                  (and (symbol? r) (not (contains? env r)))
                  (list 'quote (symbol (or (resolve/resolve-name (:scope opts) r) (str r))))

                  :else r)]
      (list 'kimun.declare.impl/emit r-sym line
            [(resolve/arg-form opts env resolver a)
             (resolve/arg-form opts env resolver b)]
            st (form-by form line) (form-note form line)))))

(defn- define!
  "Registers relation `r` with `doc` and optional `{:kind k}` (default `:property`)."
  [st r doc line by opts]
  (when-not (and (string? doc) (not (str/blank? doc)))
    (fail :declare/bad-relation (str "relation `" r "` needs a non-empty docstring") line {:relation r}))
  (when (and (some? opts) (not (map? opts)))
    (fail :declare/bad-relation (str "the options of relation `" r "` must be a map, got " (pr-str opts)) line {:relation r}))
  (let [kind (or (:kind opts) :property)]
    (when-not (contains? types/relation-kinds kind)
      (fail :declare/bad-relation
            (str "relation `" r "` has unknown :kind " (pr-str kind) "; expected one of :object, :datatype, :annotation, :property")
            line {:relation r :kind kind}))
    (when-let [from (get-in @st [:referred (str r)])]
      (fail :declare/relation-conflict
            (str "relation `" r "` is defined in context `" (:context @st) "` but it is also imported from context `" from "` by :refer: rename one of them")
            line {:relation (str r) :contexts [(str (:context @st)) from]}))
    (if-let [old (get-in @st [:relations (str r)])]
      (when (or (not= (:doc old) doc) (not= (or (:kind old) :property) kind))
        (fail :declare/relation-redefined (str "relation `" r "` is already defined with another docstring or :kind") line {:relation r}))
      (swap! st (fn [s]
                  (-> s
                      (assoc-in [:relations (str r)]
                                {:doc doc :kind kind :how (or (:ns-how s) :declared) :by (or by (:ns-by s))})
                      (cond-> (:scope s)
                        (update-in [:scope :local] (fnil conj #{}) (str r)))))))
    nil))

(defn- relation-macro
  "The sci macro `relation`: `(relation name \"doc\")` or `(relation name \"doc\" {:kind k})`."
  [st]
  (with-meta
    (fn [form _env & args]
      (let [line (or (:line (meta form)) 0)
            [r doc opts] args]
        (when-not (<= 2 (count args) 3)
          (fail :declare/bad-relation "`relation` takes a name, a docstring, and an optional options map: (relation name \"doc\" {:kind :object})" line {:arity (count args)}))
        (when-not (and (symbol? r) (nil? (namespace r)))
          (fail :declare/bad-relation "the name of a relation must be a plain symbol" line {:name (pr-str r)}))
        (let [def-call (list 'kimun.declare.impl/define (list 'quote r) doc line st (form-by form line) opts)]
          (if (contains? gate/no-local-macro-syms r)
            def-call
            (list 'do
                  def-call
                  (list 'defmacro r '[& args]
                        (list 'kimun.declare.impl/expand st (list 'quote (symbol (str (:context @st)) (str r))) '&form '&env 'args 'resolve)))))))
    {:sci/macro true}))

(defn- at-fn
  "`(at path & locator)` → `{:anchor {:path path :locator [..]}}`."
  [path & locator]
  (when-not (string? path)
    (err/raise :declare/bad-arg "`at` needs the path of the file as a string" {:got (pr-str path)}))
  (with-meta {:anchor {:path path :locator (vec locator)}} {::node true}))

(defn- files-fn
  "`(files pattern)` → `{:files pattern}`, one node, unexpanded."
  [pattern]
  (when-not (and (string? pattern) (not (str/blank? pattern)))
    (err/raise :declare/bad-arg "`files` needs a pattern as a non-empty string" {:got (pr-str pattern)}))
  (with-meta {:files pattern} {::node true}))

(defn- generated-path
  "The normalized path (no leading `./`) of a `generated` at `file`:`line`, or `declare/bad-generated`
   when it is not a relative path of the project: a string, not blank, not absolute, no `..`
   or empty segments, not a folder."
  [file line path]
  (let [bad (fn [why] (fail :declare/bad-generated
                            (str file ":" line ": `generated` needs a file path inside the project, relative to its root: " why)
                            line {:file file :path (pr-str path)}))]
    (when-not (string? path) (bad (str "not a string (" (pr-str path) ")")))
    (let [p (str/replace path #"^(\./)+" "")]
      (when (or (str/blank? p) (str/starts-with? p "/") (re-find #"^[A-Za-z]:" p) (str/includes? p "\\"))
        (bad (pr-str path)))
      (when (or (str/ends-with? p "/") (some #(contains? #{"" "." ".."} %) (str/split p #"/" -1)))
        (bad (str (pr-str path) " (empty, `.` or `..` segment, or a folder)")))
      p)))

(defn- generate!
  "Registers `recipe` for `path` (`recipe-name` is the symbol it was written
   as, or nil for an inline `fn`) and returns the node `{:generated {:path
   p}}`."
  [st path recipe line recipe-name]
  (let [file (:file @st)
        p (generated-path file line path)]
    (when-not (fn? recipe)
      (fail :declare/bad-generated
            (str file ":" line ": the recipe of `" p "` must be a function (a `fn` or a `defn` of this file), got " (pr-str recipe))
            line {:file file :path p}))
    (swap! st update :generated conj (cond-> {:path p :at {:file file :line line} :context (str (:context @st)) :fn recipe}
                                     recipe-name (assoc :name recipe-name)))
    (with-meta {:generated {:path p}} {::node true})))

(defn- generated-set!
  "Registers a generation by members of a read class: `pattern` (a glob), `path-fn`
   (member path → generated path) and `recipe` (called with the ask map plus
   `:member`). Expansion happens after the readings, in ops (`generate`);
   here it only registers. Returns the node `{:generated {:path-pattern p}}`."
  [st pattern path-fn recipe line recipe-name]
  (let [file (:file @st)]
    (when-not (and (string? pattern) (not (str/blank? pattern)))
      (fail :declare/bad-generated
            (str file ":" line ": `generated` by members needs a file pattern as a non-empty string: (generated (files \"docs/*.md\") path-fn recipe)")
            line {:file file :path (pr-str pattern)}))
    (when-not (fn? path-fn)
      (fail :declare/bad-generated
            (str file ":" line ": the path function of a `generated` by members must be a function (a `fn` or a `defn` of this file), got " (pr-str path-fn))
            line {:file file :path (pr-str pattern)}))
    (when-not (fn? recipe)
      (fail :declare/bad-generated
            (str file ":" line ": the recipe of a `generated` by members must be a function (a `fn` or a `defn` of this file), got " (pr-str recipe))
            line {:file file :path (pr-str pattern)}))
    (swap! st update :generated-sets conj (cond-> {:pattern pattern :path-fn path-fn :recipe recipe
                                                     :at {:file file :line line} :context (str (:context @st))}
                                            recipe-name (assoc :name recipe-name)))
    (with-meta {:generated {:path-pattern pattern}} {::node true})))

(defn- generated-macro
  "The sci macro `generated`: `(generated path recipe)` for one file, or
   `(generated (files patrón) path-fn recipe)` by members of a read class
   (three args, the first a `(files …)` form — detected syntactically so the
   pattern is never evaluated as a `files` node); a macro only to know its line."
  [st]
  (with-meta
    (fn [form _env & args]
      (let [line (or (:line (meta form)) 0)
            first-form (first args)
            files-form? (and (seq? first-form) (symbol? (first first-form))
                             (= "files" (name (first first-form))))]
        (cond
          files-form?
          (do (when (not= 3 (count args))
                (fail :declare/bad-generated (str (:file @st) ":" line ": `generated` by members takes a pattern, a path function and a recipe: (generated (files \"docs/*.md\") path-fn recipe)")
                      line {:file (:file @st) :arity (count args)}))
              (list 'kimun.declare.impl/generated-set st (second first-form) (second args) (nth args 2) line
                    (when (symbol? (nth args 2)) (str (nth args 2)))))
          :else
          (do (when (not= 2 (count args))
                (fail :declare/bad-generated (str (:file @st) ":" line ": `generated` takes a path and a recipe: (generated \"docs/x.md\" recipe)")
                      line {:file (:file @st) :arity (count args)}))
              (list 'kimun.declare.impl/generated st (first args) (second args) line
                    (when (symbol? (second args)) (str (second args))))))))
    {:sci/macro true}))

(defn- reading!
  "Registers the reader `f` of the files `conjunto` (a `(files pattern)` node) and returns nil.
   Nothing is opened or run here."
  [st conjunto f line ids?]
  (let [file (:file @st)
        bad (fn [why] (fail :declare/bad-reading (str file ":" line ": `reading` " why) line {:file file}))]
    (when-not (and (map? conjunto) (string? (:files conjunto)) (node? conjunto))
      (bad (str "needs a (files \"pattern\") as its first argument, got " (pr-str conjunto))))
    (when-not (fn? f)
      (bad (str "needs a function of the file as its second argument (a `fn` or a `defn` of this file), got " (pr-str f))))
    (swap! st update :readings conj (cond-> {:pattern (:files conjunto) :at {:file file :line line} :context (str (:context @st)) :fn f :st st}
                                     ids? (assoc :ids? true)))
    nil))

(defn- reading-macro
  "The sci macro `reading`: `(reading (files pattern) reader)`; a macro only to know its line."
  [st]
  (with-meta
    (fn [form _env & args]
      (let [line (or (:line (meta form)) 0)
            ids? (and (= 3 (count args)) (= :ids (nth args 2)))]
        (when-not (or (= 2 (count args)) ids?)
          (fail :declare/bad-reading (str (:file @st) ":" line ": `reading` takes a set of files and a reader, and optionally :ids: (reading (files \"docs/*.md\") (fn [doc] …))")
                line {:file (:file @st) :arity (count args)}))
        (list 'kimun.declare.impl/reading st (first args) (second args) line ids?)))
    {:sci/macro true}))

(defn- ext-name
  "Extracts a non-blank string name from string, symbol, or keyword `x`, or fails with `err-type`."
  [err-type file line label x]
  (let [s (cond
            (string? x)  x
            (symbol? x)  (str x)
            (keyword? x) (if-let [ns-part (namespace x)]
                           (str ns-part "/" (name x))
                           (name x))
            :else        nil)]
    (when-not (and (string? s) (not (str/blank? s)))
      (fail err-type (str file ":" line ": " label " must be a non-blank name, got " (pr-str x))
            line {:file file :got (pr-str x)}))
    s))

(defn- def-type!
  "Validates and registers a governed `(def-type name spec)` on `st`."
  [st nm spec line by]
  (let [file (:file @st)
        type-str (ext-name :declare/bad-type file line "type name" nm)
        check (types/valid-type-def? spec)]
    (when-not (:ok? check)
      (fail :declare/bad-type
            (str file ":" line ": invalid `def-type` `" type-str "`: " (:error check))
            line {:file file :name type-str :error (:error check)}))
    (let [entry {:name type-str :spec spec :at {:file file :line line} :context (str (:context @st)) :how :declared :by by}]
      (swap! st (fn [s]
                  (-> s
                      (assoc-in [:types type-str] entry)
                      (cond-> (:scope s)
                        (update-in [:scope :local-types] (fnil conj #{}) type-str)))))
      entry)))

(defn- expand-def-type
  "Macro body of `(def-type name spec)`."
  [st form env args resolver]
  (let [line (or (:line (meta form)) 0)
        opts (resolve-opts @st false)]
    (when (not= 2 (count args))
      (fail :declare/bad-type (str (:file @st) ":" line ": `def-type` takes a name and a spec map")
            line {:file (:file @st) :arity (count args)}))
    (list 'kimun.declare.impl/def-type st
          (resolve/name-arg-form opts env resolver (first args))
          (second args)
          line
          (form-by form line))))

(defn- type-of!
  "Records a type binding on `st` and emits an `\"isa\"` proposition `(target -> {:term type-str})`."
  [st target type-nm line by]
  (let [file (:file @st)
        type-str (ext-name :declare/bad-type file line "type name" type-nm)
        target-node (node-of "type-of" line target)
        entry {:target target-node
               :type type-str
               :kind (types/node-kind target-node)
               :at {:file file :line line}
               :context (str (:context @st))
               :how :declared
               :by by}]
    (when-not *sink*
      (swap! st update :type-bindings (fnil conj []) entry))
    (emit-nodes! st "isa" line target-node {:term type-str} by)))

(defn- expand-type-of
  "Macro body of `(type-of target type-name)`."
  [st form env args resolver]
  (let [line (or (:line (meta form)) 0)
        opts (resolve-opts @st true)]
    (when (not= 2 (count args))
      (fail :declare/bad-type (str (:file @st) ":" line ": `type-of` takes a target and a type name")
            line {:file (:file @st) :arity (count args)}))
    (list 'kimun.declare.impl/type-of st
          (resolve/arg-form opts env resolver (first args))
          (resolve/name-arg-form opts env resolver (second args))
          line
          (form-by form line))))

(defn- def-plugin!
  "Validates and registers a governed `(def-plugin name spec)` on `st`."
  [st nm spec line by]
  (let [file (:file @st)
        plugin-str (ext-name :declare/bad-plugin file line "plugin name" nm)
        check (types/valid-plugin-def? spec)]
    (when-not (:ok? check)
      (fail :declare/bad-plugin
            (str file ":" line ": invalid `def-plugin` `" plugin-str "`: " (:error check))
            line {:file file :name plugin-str :error (:error check)}))
    (let [entry {:name plugin-str :spec (dissoc spec :handler) :at {:file file :line line} :context (str (:context @st)) :how :declared :by by}]
      (swap! st assoc-in [:plugins plugin-str] entry)
      entry)))

(defn- expand-def-plugin
  "Macro body of `(def-plugin name spec)`."
  [st form env args resolver]
  (let [line (or (:line (meta form)) 0)
        opts (resolve-opts @st false)]
    (when (not= 2 (count args))
      (fail :declare/bad-plugin (str (:file @st) ":" line ": `def-plugin` takes a name and a spec map")
            line {:file (:file @st) :arity (count args)}))
    (list 'kimun.declare.impl/def-plugin st
          (resolve/name-arg-form opts env resolver (first args))
          (second args)
          line
          (form-by form line))))

(defn- def-view!
  "Validates and registers a declared `(def-view name \"doc\" spec)` on `st`;
   raises `:view/invalid` (with `:file` and `:line`) on a blank docstring or
   an invalid spec (`kimun.kernel.graph.db/check-view-spec`)."
  [st nm doc spec line by]
  (let [file (:file @st)
        view-str (ext-name :view/invalid file line "view name" nm)
        bad (fn [msg] (fail :view/invalid (str file ":" line ": `def-view` `" view-str "`: " msg)
                            line {:file file :name view-str}))]
    (when-not (and (string? doc) (not (str/blank? doc)))
      (bad "needs a non-empty docstring: (def-view name \"doc\" {:focus ...})"))
    (err/rescue (fn [e] (bad (ex-message e))) (kdb/check-view-spec spec))
    (let [entry {:name view-str :doc doc :spec spec :at {:file file :line line} :context (str (:context @st)) :how :declared :by by}]
      (swap! st assoc-in [:views view-str] entry)
      entry)))

(defn- expand-def-view
  "Macro body of `(def-view name \"doc\" spec)`."
  [st form env args resolver]
  (let [line (or (:line (meta form)) 0)
        opts (resolve-opts @st false)]
    (when (not= 3 (count args))
      (fail :view/invalid (str (:file @st) ":" line ": `def-view` takes a name, a docstring and a spec map")
            line {:file (:file @st) :arity (count args)}))
    (list 'kimun.declare.impl/def-view st
          (resolve/name-arg-form opts env resolver (first args))
          (second args)
          (nth args 2)
          line
          (form-by form line))))

(defn- def-projection!
  "Validates and registers a declared `(def-projection name \"doc\" spec)` on `st`;
   raises `:projection/invalid` (with `:file` and `:line`) on a blank docstring or
   invalid spec (`kimun.kernel.graph.db/check-projection-spec`)."
  [st nm doc spec line by]
  (let [file (:file @st)
        proj-str (ext-name :projection/invalid file line "projection name" nm)
        bad (fn [msg] (fail :projection/invalid (str file ":" line ": `def-projection` `" proj-str "`: " msg)
                            line {:file file :name proj-str}))]
    (when-not (and (string? doc) (not (str/blank? doc)))
      (bad "needs a non-empty docstring: (def-projection name \"doc\" {:class ...})"))
    (let [norm-spec (err/rescue (fn [e] (bad (ex-message e))) (kdb/check-projection-spec spec))
          entry {:name proj-str :doc doc :spec norm-spec :at {:file file :line line} :context (str (:context @st)) :how :declared :by by}]
      (swap! st assoc-in [:projections proj-str] entry)
      entry)))

(defn- expand-def-projection
  "Macro body of `(def-projection name \"doc\" spec)`."
  [st form env args resolver]
  (let [line (or (:line (meta form)) 0)
        opts (resolve-opts @st false)]
    (when (not= 3 (count args))
      (fail :projection/invalid (str (:file @st) ":" line ": `def-projection` takes a name, a docstring and a spec map")
            line {:file (:file @st) :arity (count args)}))
    (list 'kimun.declare.impl/def-projection st
          (resolve/name-arg-form opts env resolver (first args))
          (second args)
          (resolve/expand-projection-spec opts env resolver (nth args 2))
          line
          (form-by form line))))

(defn- def-hook!
  "Validates and registers a declared `(def-hook name \"doc\" spec)` on `st`
   (spec without its `:run` function); raises `:declare/bad-hook` (with `:file`
   and `:line`) on a blank docstring or an invalid spec
   (`kimun.kernel.graph.db/check-hook-spec`)."
  [st nm doc spec line by]
  (let [file (:file @st)
        hook-str (ext-name :declare/bad-hook file line "hook name" nm)
        bad (fn [msg] (fail :declare/bad-hook (str file ":" line ": `def-hook` `" hook-str "`: " msg)
                            line {:file file :name hook-str}))]
    (when-not (and (string? doc) (not (str/blank? doc)))
      (bad "needs a non-empty docstring: (def-hook name \"doc\" {:on #{:manual} ...})"))
    (err/rescue (fn [e] (bad (ex-message e))) (kdb/check-hook-spec spec))
    (let [entry {:name hook-str :doc doc :spec (dissoc spec :run) :at {:file file :line line} :context (str (:context @st)) :how :declared :by by}]
      (swap! st assoc-in [:hooks hook-str] entry)
      entry)))

(defn- expand-def-hook
  "Macro body of `(def-hook name \"doc\" spec)`; a literal Datalog `:when` of the
   spec is quoted so its `?vars` are not evaluated."
  [st form env args resolver]
  (let [line (or (:line (meta form)) 0)
        opts (resolve-opts @st false)
        spec (nth args 2 nil)]
    (when (not= 3 (count args))
      (fail :declare/bad-hook (str (:file @st) ":" line ": `def-hook` takes a name, a docstring and a spec map")
            line {:file (:file @st) :arity (count args)}))
    (list 'kimun.declare.impl/def-hook st
          (resolve/name-arg-form opts env resolver (first args))
          (second args)
          (if (and (map? spec) (or (vector? (:when spec)) (map? (:when spec))))
            (assoc spec :when (list 'quote (:when spec)))
            spec)
          line
          (form-by form line))))

(defn- split-cmd-name
  "Splits `plugin/cmd` string, defaulting plugin to `ctx` when unqualified."
  [ctx s]
  (if-let [idx (str/index-of s "/")]
    [(subs s 0 idx) (subs s (inc idx))]
    [(str ctx) s]))

(defn- def-command!
  "Validates and registers a governed `(def-command ...)` descriptor and optional
   handler function on `st`."
  [st line args by]
  (let [file (:file @st)
        ctx (str (:context @st))
        [plugin-str cmd-str spec handler]
        (case (count args)
          2 (let [[target spec] args
                  target-str (ext-name :declare/bad-command file line "command name" target)
                  [p c] (split-cmd-name ctx target-str)]
              [p c spec (:handler spec)])
          3 (let [[a b c] args]
              (if (map? b)
                (let [target-str (ext-name :declare/bad-command file line "command name" a)
                      [p c-nm] (split-cmd-name ctx target-str)]
                  [p c-nm b (or c (:handler b))])
                [(ext-name :declare/bad-command file line "plugin name" a)
                 (ext-name :declare/bad-command file line "command name" b)
                 c
                 (:handler c)]))
          4 (let [[p c spec h] args]
              [(ext-name :declare/bad-command file line "plugin name" p)
               (ext-name :declare/bad-command file line "command name" c)
               spec
               (or h (:handler spec))]))
        check (types/valid-command-def? spec)]
    (when (or (str/blank? plugin-str) (str/blank? cmd-str))
      (fail :declare/bad-command (str file ":" line ": `def-command` plugin and command names must be non-blank")
            line {:file file :plugin plugin-str :name cmd-str}))
    (when-not (:ok? check)
      (fail :declare/bad-command
            (str file ":" line ": invalid `def-command` `" plugin-str "/" cmd-str "`: " (:error check))
            line {:file file :plugin plugin-str :name cmd-str :error (:error check)}))
    (when (and (some? handler) (not (fn? handler)))
      (fail :declare/bad-command
            (str file ":" line ": `def-command` handler must be a function, got " (pr-str handler))
            line {:file file :plugin plugin-str :name cmd-str}))
    (let [cmd-key (str plugin-str "/" cmd-str)
          entry {:plugin plugin-str
                 :name cmd-str
                 :spec (dissoc spec :handler)
                 :at {:file file :line line}
                 :context ctx
                 :how :declared
                 :by by}]
      (swap! st assoc-in [:commands cmd-key] entry)
      (when handler
        (swap! st assoc-in [:command-handlers cmd-key] handler))
      entry)))

(defn- expand-def-command
  "Macro body of `(def-command ...)`."
  [st form env args resolver]
  (let [line (or (:line (meta form)) 0)
        opts (resolve-opts @st false)
        n (count args)]
    (when-not (<= 2 n 4)
      (fail :declare/bad-command
            (str (:file @st) ":" line ": `def-command` takes 2 to 4 arguments")
            line {:file (:file @st) :arity n}))
    (let [quoted-args (case n
                        2 [(resolve/name-arg-form opts env resolver (first args)) (second args)]
                        3 [(resolve/name-arg-form opts env resolver (first args))
                           (resolve/name-arg-form opts env resolver (second args))
                           (nth args 2)]
                        4 [(resolve/name-arg-form opts env resolver (first args))
                           (resolve/name-arg-form opts env resolver (second args))
                           (nth args 2)
                           (nth args 3)])]
      (list 'kimun.declare.impl/def-command st line quoted-args (form-by form line)))))

(defn- store-namespace!
  "Registers the project's single `(store-namespace p {:iri ...})` on `st`."
  [st prefix opts line by]
  (let [[p iri] (gate/check-store-ns-args line prefix opts)
        file (:file @st)]
    (when-let [existing (:store-namespace @st)]
      (fail :declare/duplicate-namespace
            (str file ":" line ": duplicate `store-namespace` `" p "` (already declared `" (:prefix existing) "`)")
            line {:existing existing :prefix p}))
    (let [entry {:prefix p :iri iri :context (str (:context @st)) :at {:file file :line line}
                 :how (or (:ns-how @st) :declared) :by (or by (:ns-by @st))}]
      (swap! st assoc :store-namespace entry)
      entry)))

(defn- store-link!
  "Registers an external `(store-link p {:iri ...})` on `st`."
  [st prefix opts line by]
  (let [[p iri] (gate/check-store-ns-args line prefix opts)
        file (:file @st)
        entry {:prefix p :iri iri :context (str (:context @st)) :at {:file file :line line}
               :how (or (:ns-how @st) :declared) :by (or by (:ns-by @st))}]
    (swap! st assoc-in [:store-links p] entry)
    entry))

(defn- expand-store-ns
  "Macro body of `(store-namespace prefix {:iri iri})` and `(store-link prefix {:iri iri})`."
  [st fn-sym form args]
  (let [line (or (:line (meta form)) 0)]
    (when (not= 2 (count args))
      (fail :declare/bad-arg (str (:file @st) ":" line ": takes 2 arguments (prefix {:iri ...})")
            line {:arity (count args)}))
    (let [[p opts] args
          p-form (if (symbol? p) (list 'quote p) p)]
      (list fn-sym st p-form opts line (form-by form line)))))

(defn- vocab-macros-src
  "Sci source defining `def-type`, `type-of`, `def-plugin`, `def-command`, `q`,
   `d-q`, and `d-pull` macros in the file's context namespace so they receive
   sci's real `resolve` and support unquoted Datalog queries."
  []
  (str/join
   "\n"
   ["(defmacro def-type [& args] (kimun.declare.impl/expand-def-type &form &env args resolve))"
    "(defmacro assert-prop [& args] (kimun.declare.impl/expand-assert-prop &form &env args resolve))"
    "(defmacro type-of [& args] (kimun.declare.impl/expand-type-of &form &env args resolve))"
    "(defmacro def-plugin [& args] (kimun.declare.impl/expand-def-plugin &form &env args resolve))"
    "(defmacro def-command [& args] (kimun.declare.impl/expand-def-command &form &env args resolve))"
    "(defmacro def-view [& args] (kimun.declare.impl/expand-def-view &form &env args resolve))"
    "(defmacro def-projection [& args] (kimun.declare.impl/expand-def-projection &form &env args resolve))"
    "(defmacro def-hook [& args] (kimun.declare.impl/expand-def-hook &form &env args resolve))"
    "(defmacro store-namespace [& args] (kimun.declare.impl/expand-store-namespace &form args))"
    "(defmacro store-link [& args] (kimun.declare.impl/expand-store-link &form args))"
    "(defmacro q [& args] (list* 'kimun.declare.impl/ro-q (if (and (vector? (first args)) (some #{:find} (first args))) (cons (list 'quote (first args)) (rest args)) args)))"
    "(defmacro d-q [& args] (list* 'kimun.declare.impl/ro-dq (if (and (vector? (first args)) (some #{:find} (first args))) (cons (list 'quote (first args)) (rest args)) args)))"
    "(defmacro d-pull [& args] (let [[p e] args] (list 'kimun.declare.impl/ro-dpull (if (and (vector? p) (some #{'*} p)) (list 'quote p) p) e)))"]))

(defn- emit-shape-kv!
  "Emits triples `[subj pred val]` for `(sh/NodeShape ...)` into declare `st`."
  [st line by subj salt [pred-str v]]
  (cond
    (and (map? v) (contains? v :kimun/shape-map))
    (let [b {:term (str "_" (gate/sha256-hex20 (str salt "\n" pred-str "\n" (pr-str v))))}]
      (emit-nodes! st pred-str line subj b by)
      (doseq [[i pair] (map-indexed vector (:kimun/shape-map v))]
        (emit-shape-kv! st line by b (str salt "/" i) pair)))

    (and (vector? v) (seq v) (every? #(and (map? %) (contains? % :kimun/shape-map)) v))
    (doseq [[i m] (map-indexed vector v)
            :let [b {:term (str "_" (gate/sha256-hex20 (str salt "\n" pred-str "\n" i "\n" (pr-str m))))}]]
      (emit-nodes! st pred-str line subj b by)
      (doseq [[j pair] (map-indexed vector (:kimun/shape-map m))]
        (emit-shape-kv! st line by b (str salt "/" i "/" j) pair)))

    :else
    (emit-nodes! st pred-str line subj (node-of pred-str line v) by)))

(defn- node-shape!
  "Registers `(sh/NodeShape S spec-map)` as `(vocab.rdf/type S vocab.sh/NodeShape)`
   plus its property propositions."
  [st line shape-val kvs by]
  (let [s-node (node-of "vocab.sh/NodeShape" line shape-val)
        root-p (emit-nodes! st "vocab.rdf/type" line s-node {:term "vocab.sh/NodeShape"} by)]
    (doseq [[i pair] (map-indexed vector kvs)]
      (emit-shape-kv! st line by s-node (str (:id root-p) "/" i) pair))
    root-p))

(defn- expand-node-shape
  "Macro body of `(sh/NodeShape S spec-map)`."
  [st form env args resolver]
  (let [line (or (:line (meta form)) 0)
        opts (resolve-opts @st false)]
    (when-not (= 2 (count args))
      (fail :declare/arity (str "`sh/NodeShape` takes 2 arguments (shape spec-map), got " (count args))
            line {:arity (count args)}))
    (let [[s-sym spec] args]
      (when-not (map? spec)
        (fail :declare/bad-arg "`sh/NodeShape` second argument must be a spec map" line {:got (pr-str spec)}))
      (let [s-form (resolve/arg-form opts env resolver s-sym)
            kvs (mapv (fn [[k v]]
                        [(gate/expand-shape-key (:aliases opts) k)
                         (resolve/expand-shape-val opts env resolver v)])
                      spec)]
        (list 'kimun.declare.impl/node-shape st line s-form kvs (form-by form line))))))

(defn- make-ctx
  "A fresh isolated sci context; nothing of the host is exposed. The
   vocabulary lives in the namespace of the file's `context` (sci evaluates in
   the namespace of the calling process unless told otherwise, so the
   evaluation is pinned to this one by `read-declarations`)."
  [st context extra-namespaces]
  (let [ro-query-fns
        {'d-schema  (fn [] {})
         'd-backend (fn [] :declare)
         'about     (fn ([_] {:results []}) ([_ _] {:results []}))
         'about-path (fn [_] {:results []})
         'terms     (fn [] [])
         'typed     (fn ([] (vec (or (:type-bindings @st) []))) ([_] (vec (or (:type-bindings @st) []))))
         'types     (fn [] (or (:types @st) {}))
         'plugins   (fn [] (or (:plugins @st) {}))
         'commands  (fn ([] (or (:commands @st) {})) ([p] (into {} (filter (fn [[_ v]] (= (str p) (:plugin v)))) (:commands @st))))
         'relations (fn [] (or (:relations @st) {}))
         'views     (fn [] (vec (sort-by :name (vals (:views @st)))))
         'projections (fn [] (vec (sort-by :name (vals (:projections @st)))))
         'shape-violations (fn ([_] []) ([_ _] []))
         'declaration-errors (fn [] [])
         'scxml-machines (fn [] [])
         'scxml-current-state (fn [_ _] nil)
         'scxml-transition (fn ([_ _ _] nil) ([_ _ _ _] nil))
         'scxml-on-retract (fn [_ _] nil)
         'scxml-undo (fn [_ _] nil)
         'scxml-check-change (fn ([] []) ([_] nil))
         'list-files (fn ([] []) ([_] []))
         'read-file (fn [_] nil)
         'write-file! (fn ([_ _] nil) ([_ _ _] nil))
         'save-blocks! (fn ([_ _] nil) ([_ _ _] nil))
         'save-many! (fn ([_] nil) ([_ _] nil))
         'declare-add! (fn ([_ _] nil) ([_ _ _] nil))
         'write-projection! (fn ([_ _] nil) ([_ _ _] nil))
         'decompose-doc (fn [_] nil)
         'fire-hook! (fn ([_] nil) ([_ _] nil))
         'summary   (fn [] {:relations     (count (:relations @st))
                            :propositions  (count (:props @st))
                            :types         (count (:types @st))
                            :type-bindings (count (:type-bindings @st))
                            :plugins       (count (:plugins @st))
                            :commands      (count (:commands @st))})
         'help      (fn [] [])}]
    (sci/init
     {:readers literal/tag-reader
      :namespaces (merge extra-namespaces
                         {'clojure.core {'parse-long parse-long}
                          context (merge ro-query-fns
                                         {'relation  (relation-macro st)
                                          'at        at-fn
                                          'files     files-fn
                                          'generated (generated-macro st)
                                          'reading   (reading-macro st)})
                          'kimun.declare.impl {'emit                   (fn [r line args st' by note] (emit! st' r line (first args) (second args) by note))
                                               'define                 (fn [r doc line st' by opts] (define! st' r doc line by opts))
                                               'generated              (fn [st' path recipe line recipe-name] (generate! st' path recipe line recipe-name))
                                               'generated-set          (fn [st' pattern path-fn recipe line recipe-name] (generated-set! st' pattern path-fn recipe line recipe-name))
                                               'reading                (fn [st' conjunto f line ids?] (reading! st' conjunto f line ids?))
                                               'def-type               (fn [st' nm spec line by] (def-type! st' nm spec line by))
                                               'type-of                (fn [st' target type-nm line by] (type-of! st' target type-nm line by))
                                               'def-plugin             (fn [st' nm spec line by] (def-plugin! st' nm spec line by))
                                               'def-command            (fn [st' line args by] (def-command! st' line args by))
                                               'def-view               (fn [st' nm doc spec line by] (def-view! st' nm doc spec line by))
                                               'def-projection         (fn [st' nm doc spec line by] (def-projection! st' nm doc spec line by))
                                               'def-hook               (fn [st' nm doc spec line by] (def-hook! st' nm doc spec line by))
                                               'store-namespace        (fn [st' p opts line by] (store-namespace! st' p opts line by))
                                               'store-link             (fn [st' p opts line by] (store-link! st' p opts line by))
                                               'ro-q                   (fn [& _] (:props @st))
                                               'ro-dq                  (fn [& _] #{})
                                               'ro-dpull               (fn [_ _] nil)
                                               'expand-assert-prop     (fn [form env args resolver] (expand-assert-prop st form env args resolver))
                                               'expand-def-type        (fn [form env args resolver] (expand-def-type st form env args resolver))
                                               'expand-type-of         (fn [form env args resolver] (expand-type-of st form env args resolver))
                                               'expand-def-plugin      (fn [form env args resolver] (expand-def-plugin st form env args resolver))
                                               'expand-def-command     (fn [form env args resolver] (expand-def-command st form env args resolver))
                                               'expand-def-view        (fn [form env args resolver] (expand-def-view st form env args resolver))
                                               'expand-def-projection  (fn [form env args resolver] (expand-def-projection st form env args resolver))
                                               'expand-def-hook        (fn [form env args resolver] (expand-def-hook st form env args resolver))
                                               'expand-store-namespace (fn [form args] (expand-store-ns st 'kimun.declare.impl/store-namespace form args))
                                               'expand-store-link      (fn [form args] (expand-store-ns st 'kimun.declare.impl/store-link form args))
                                               'expand                 expand
                                               'expand-as              (fn [r form env args resolver] (expand st r form env args resolver))
                                               'ambiguous-name         (fn [form sym-str cands]
                                                                         (fail :declare/ambiguous-name
                                                                               (str "ambiguous unqualified name `" sym-str "` in context `" (:context @st) "`: defined in "
                                                                                    (str/join ", " cands) "; qualify with a prefix or set {:vocab ...}")
                                                                               (or (:line (meta form)) 0)
                                                                               {:symbol sym-str :context (str (:context @st)) :candidates cands}))
                                               'ambiguous-prefix       (fn [form prefix sym-str cands]
                                                                         (fail :declare/ambiguous-prefix
                                                                               (str "ambiguous prefix `" prefix "` in context `" (:context @st) "`: matches "
                                                                                    (str/join ", " cands) "; add an explicit `:as` alias")
                                                                               (or (:line (meta form)) 0)
                                                                               {:prefix prefix :symbol sym-str :context (str (:context @st)) :candidates cands}))
                                               'node-shape             (fn [st' line s kvs by] (node-shape! st' line s kvs by))
                                               'expand-node-shape      (fn [form env args resolver] (expand-node-shape st form env args resolver))}})
      :classes #?(:clj {'Long Long 'java.lang.Long Long} :cljs {})
      :deny gate/denied-symbols})))

(defn- declared-in
  "The first ex-data with a `:declare/*` type along the cause chain of `e`."
  [e]
  (loop [x e]
    (cond (nil? x) nil
          (some-> (ex-data x) :type namespace #{"declare" "view" "graph" "projection"}) (ex-data x)
          :else (recur (ex-cause x)))))

(defn- rethrow
  "Turns anything thrown while evaluating a form into a declared error with
   file and line (the line of the failing form when sci knows none)."
  [e file form-line]
  (let [d (declared-in e)
        sci-d (ex-data e)
        msg (or (ex-message (some #(when (some-> (ex-data %) :type namespace #{"declare" "view" "graph" "projection"}) %)
                                  (take-while some? (iterate ex-cause e))))
                (ex-message e))]
    (if d
      (err/raise (:type d) (str file ":" (:line d form-line) ": " msg) (assoc (dissoc d :type) :file file :line (or (:line d) form-line)))
      (let [line (or (:line sci-d) form-line)
            unresolved? (str/includes? (str (ex-message e)) "Unable to resolve")]
        (err/raise (if unresolved? :declare/unresolved :declare/eval)
                   (str file ":" line ": " (ex-message e) (when unresolved? " (not a relation defined with `relation` in this file, nor part of the vocabulary)"))
                   {:file file :line line})))))

(defn- libspec
  "The import `{:context :as :refer :line}` of one `:require` libspec of the
   `ns` form of `file`, or a declared `ns-clauses` error: only a context name, or
   `[context :as alias]` / `[context :refer [relation …]]`, are accepted. The line is the
   one the reader gives the libspec (`scan` reads with `:location?` for every form), so two
   libspecs of the same context have their own line; `ns-line` when it has none."
  [file ns-line spec]
  (let [line (or (:line (meta spec)) ns-line)
        bad (fn [why] (fail :declare/ns-clauses (str "`:require` accepts only a context, `[context :as alias]` or `[context :refer [relation …]]`: " why)
                            line {:file file}))
        plain? (fn [x] (and (symbol? x) (nil? (namespace x))))]
    (cond
      (plain? spec) {:context spec :line line}
      (and (vector? spec) (plain? (first spec)))
      (let [opts (rest spec)]
        (when (odd? (count opts)) (bad (pr-str spec)))
        (reduce (fn [m [k v]]
                  (case k
                    :as (if (plain? v) (assoc m :as v) (bad (str ":as needs a plain symbol in " (pr-str spec))))
                    :refer (if (and (vector? v) (every? plain? v)) (assoc m :refer v) (bad (str ":refer needs a vector of relation names in " (pr-str spec))))
                    (bad (str "unsupported option " (pr-str k) " in " (pr-str spec)))))
                {:context (first spec) :line line}
                (partition 2 opts)))
      :else (bad (pr-str spec)))))

(defn- reserved-context?
  "True when the context name `nm` (a symbol) is `clojure`, `user`, `sci`, `kimun.declare` or
   anything under `clojure.`, `sci.` or `kimun.declare.`: names the evaluator or the language use."
  [nm]
  (let [n (str nm)]
    (boolean (or (#{"clojure" "user" "sci" "kimun.declare"} n)
                 (some #(str/starts-with? n %) ["clojure." "sci." "kimun.declare."])))))

(defn- ns-info
  "`{:context sym :requires [import…] :line n :ns-how kw :ns-by s}` of the `(ns …)`
   form, or a declared error."
  [file form]
  (let [line (or (:line (meta form)) 1)
        [_ nm & more] form
        require? (fn [c] (and (seq? c) (= :require (first c))))
        attrs (first (filter map? more))]
    (when-not (and (symbol? nm) (nil? (namespace nm)))
      (fail :declare/ns-clauses "`ns` needs a plain symbol name" line {:file file}))
    (when (reserved-context? nm)
      (fail :declare/reserved-context
            (str "context `" nm "` is reserved (the name of the language or of the evaluator): a declaration there could shadow what the language needs; choose another `ns` name")
            line {:file file :context (str nm)}))
    (when (some #(not (or (string? %) (map? %) (require? %))) more)
      (fail :declare/ns-clauses "`ns` accepts only a name, a docstring, an attribute map and `(:require …)` of other contexts in a declaration file" line {:file file}))
    (when (and (contains? attrs :how) (not (contains? kdb/hows (:how attrs))))
      (fail :declare/ns-clauses (str "unsupported :how " (pr-str (:how attrs)) " in ns attribute map") line {:file file}))
    (when (and (contains? attrs :by) (not (or (nil? (:by attrs)) (string? (:by attrs)))))
      (fail :declare/ns-clauses (str ":by in ns attribute map must be a string or nil, got " (pr-str (:by attrs))) line {:file file}))
    (when (and (contains? attrs :vocab)
               (let [v (:vocab attrs)]
                 (not (and (symbol? v) (nil? (namespace v))))))
      (fail :declare/ns-clauses (str ":vocab in ns attribute map must be a plain context symbol, got " (pr-str (:vocab attrs))) line {:file file}))
    (when (and (contains? attrs :default-prefix)
               (let [p (:default-prefix attrs)]
                 (not (and (string? p) (not (str/blank? p))))))
      (fail :declare/ns-clauses (str ":default-prefix in ns attribute map must be a non-blank string, got " (pr-str (:default-prefix attrs))) line {:file file}))
    (let [reqs (vec (mapcat (fn [c] (map #(libspec file line %) (rest c))) (filter require? more)))
          v (:vocab attrs)
          reqs (if (and v (not (some #(= v (:context %)) reqs)))
                 (conj reqs {:context v :line line})
                 reqs)]
      {:context nm :line line
       :ns-how (:how attrs)
       :ns-by (:by attrs)
       :iri (:iri attrs)
       :vocab v
       :default-prefix (:default-prefix attrs)
       ;; Stdlib requires ([clojure.string :as str], [sci.core …]) are namespace
       ;; imports, not context requires: sci resolves them from the ns form itself
       ;; against its default namespaces. Treating them as contexts made every
       ;; such require a spurious declare/unknown-context (tutor_apoe, 2026-12-15).
       :requires (vec (remove #(reserved-context? (:context %)) reqs))})))

(defn- syntax-error
  "Raises the error of a text of `file` that does not read (`e`, from the reader):
   `:graph/bad-literal` when a tagged literal has a bad form (its data plus `:file`
   and `:line`, the reader `rdr`'s line when the error has none), else `declare/syntax`."
  [e file rdr]
  (let [line (or (:line (ex-data e)) 1)
        lit (some #(when (= :graph/bad-literal (:type (ex-data %))) %) (take-while some? (iterate ex-cause e)))]
    (if lit
      (let [line (or (:line (ex-data e)) (sci/get-line-number rdr) 1)]
        (err/raise :graph/bad-literal (str file ":" line ": " (ex-message lit)) (assoc (dissoc (ex-data lit) :type) :file file :line line)))
      (err/raise :declare/syntax (str file ":" line ": " (ex-message e)) {:file file :line line}))))

(defn- scan
  "First pass over `text` (file `file`): syntax, and the `ns` form, which must
   be the first and only one. Returns `ns-info`."
  [text file]
  (let [scan-ctx (sci/init {:readers literal/tag-reader})
        rdr (sci/reader (str text))
        eof (Object.)
        next-form (fn []
                    (try (sci/parse-next scan-ctx rdr {:eof eof :location? (fn [_] true)})
                         (catch Exception e
                           (syntax-error e file rdr))))]
    (loop [first? true info nil]
      (let [form (next-form)]
        (if (identical? form eof)
          (or info (err/raise :declare/no-context (str file ":1: the file has no (ns context.name)") {:file file :line 1}))
          (let [line (or (:line (meta form)) 1)
                ns-form? (and (seq? form) (= 'ns (first form)))]
            (cond
              (and first? (not ns-form?))
              (err/raise :declare/no-context
                         (str file ":" line ": the first form must be (ns context.name): a proposition without a context is not a proposition")
                         {:file file :line line})

              (and ns-form? (not first?))
              (err/raise :declare/no-context (str file ":" line ": a second `ns`: one context per file") {:file file :line line})

              :else
              (recur false (if ns-form? (try (ns-info file form) (catch clojure.lang.ExceptionInfo e (rethrow e file line))) info)))))))))

(defn- prelude
  "Source that defines, in the sci namespace of the required context `ctx-sym`,
   one macro per relation name in `names`; each stores its propositions under
   the qualified relation `ctx/name`."
  [ctx-sym names]
  (let [rel-lines (map (fn [n] (str "(defmacro " n " [& args] (kimun.declare.impl/expand-as '" ctx-sym "/" n " &form &env args resolve))"))
                       names)
        sh-line (when (= 'vocab.sh ctx-sym)
                  ["(defmacro NodeShape [& args] (kimun.declare.impl/expand-node-shape &form &env args resolve))"])]
    (str/join "\n" (concat rel-lines sh-line))))

(def default-timeout-ms
  "How long one file may take to evaluate, unless the `:timeout-ms` option says otherwise."
  10000)

(defn run-limited
  "Calls `f` on a daemon thread and waits at most `timeout-ms` for it; returns its value,
   rethrows what it threw, or raises `declare/timeout` for `file`. The JVM (and Babashka's
   native image) cannot stop a thread that does not cooperate: after a timeout the thread is
   interrupted and ABANDONED, so a loop like `(loop [] (recur))` keeps a core busy until the
   process ends. It is a daemon (it never keeps the process alive) of minimum priority."
  [file timeout-ms f]
  (let [result (promise)
        bound (bound-fn* f)
        t (doto (Thread. nil (fn [] (deliver result (try {:value (bound)} (catch Throwable e {:error e})))) "kimun-declare-eval" 33554432)
            (.setDaemon true)
            (.setPriority Thread/MIN_PRIORITY)
            (.start))
        r (deref result timeout-ms ::timeout)]
    (cond
      (identical? r ::timeout)
      (do (.interrupt t)
          (err/raise :declare/timeout
                     (str "the file took more than " timeout-ms " ms to evaluate (an endless loop?); the evaluation was abandoned")
                     {:file file :line 1 :timeout-ms timeout-ms}))
      (:error r) (throw (:error r))
      :else (:value r))))

(defn- check-locators!
  "Raises `declare/bad-locator` when an `(at …)` node of the propositions `props` is not one of
   the forms of `kimun.kernel.anchoring.declared`."
  [props]
  (doseq [p props, node [(:a p) (:b p)]
          :when (and (map? node) (:anchor node))]
    (declared-anchors/translate (:at p) (:anchor node) {:languages languages/default})))

(defn- canon-prelude
  "SCI macro definitions exposing canonical `vocab.canon/<r>` relations directly
   inside a user declaration context."
  [canon-rels]
  (str/join
   "\n"
   (map (fn [n]
          (str "(defmacro " n " [& args] (kimun.declare.impl/expand-as 'vocab.canon/" n " &form &env args resolve))"))
        (sort canon-rels))))

(defn- evaluate-file
  "Evaluates one file whose `info` (from `scan`) is known; `imports` are the
   required contexts `[{:context sym :names [relation-name…] :rel-kinds {…} :refer […]}]`.
   Optional `::helpers` metadata on `imports` supplies exported public `fn?`
   helpers by context symbol."
  ([host text file info imports timeout-ms]
   (evaluate-file host text file info imports timeout-ms {}))
  ([host text file info imports timeout-ms {:keys [canon-kinds]}]
   (let [extra-ns (or (::helpers (meta imports)) {})
         canon-info (if (gate/vocab-context? (:context info))
                      {:shadowed [] :active-canon #{} :uses-canon? false}
                      (gate/scan-canon-usage text))
         active-canon (if (:uses-canon? canon-info) (:active-canon canon-info) #{})
         active-canon-rels (filterv #(contains? gate/canonical-relations %) active-canon)
         rel-set (fn [names] (into #{} (map str) names))
         referred (into {} (for [{c :context names :names rs :refer} imports
                                 :let [rels (rel-set names)]
                                 r rs
                                 :when (contains? rels (str r))]
                             [(str r) (str c)]))
         referred-helpers (into #{} (for [{c :context names :names rs :refer} imports
                                          :let [rels (rel-set names)
                                                hs (get extra-ns c)]
                                          r rs
                                          :when (and (not (contains? rels (str r)))
                                                     (contains? hs r))]
                                      r))
         aliases (into {} (keep (fn [{:keys [context as]}]
                                  (when as [(str as) (str context)])))
                       (:requires info))
         extra-prefixes (into {}
                              (keep (fn [{:keys [context default-prefix]}]
                                      (when default-prefix [(str context) default-prefix])))
                              imports)
         pkg-prefixes (resolve/load-default-prefixes extra-prefixes)
         vocab? (gate/vocab-context? (:context info))
         local-scan (if vocab?
                      {:local-rels #{} :local-types #{} :local-defs #{}}
                      (resolve/scan-local-defs text))
         scope (resolve/build-scope
                {:context (:context info)
                 :local (:local-rels local-scan)
                 :local-types (:local-types local-scan)
                 :refer referred
                 :aliases aliases
                 :vocab (:vocab info)
                 :required (into {} (for [{c :context ts :terms ns :names} imports]
                                      [(str c) (or (not-empty ts) (set ns))]))
                 :relations (into {} (for [{c :context ns :names} imports]
                                       [(str c) (set ns)]))
                 :pkg-prefixes pkg-prefixes
                 :active-canon active-canon})
         scoped (if vocab?
                  {:implicit-aliases {} :ambiguous-prefixes {} :auto-rels {} :ambiguous-rels {}}
                  (resolve/scoped-bindings scope (:local-defs local-scan)))
         shape-aliases (merge (into {} (map (fn [[k v]] [(str k) (str v)])) (:implicit-aliases scoped)) aliases)
         active-canon-rels (filterv (fn [r]
                                      (and (contains? gate/canonical-relations r)
                                           (not (contains? (:auto-rels scoped) r))
                                           (not (contains? (:ambiguous-rels scoped) r))
                                           (not (contains? referred r))))
                                    active-canon)
         rel-by-ctx (:relations scope)
         imported-kinds (merge
                         (into {} (for [r active-canon-rels
                                        :let [k (get canon-kinds r)]]
                                    [(str "vocab.canon/" r) (or k :property)]))
                         (into {} (for [{c :context rk :rel-kinds} imports
                                        [r-name k] rk]
                                    [(str c "/" r-name) k])))
         st (atom {:file file :host host :context (:context info) :relations {} :props [] :index {}
                   :generated [] :generated-sets [] :readings [] :types {} :type-bindings [] :plugins {} :views {} :projections {} :hooks {}
                   :commands {} :command-handlers {} :referred referred :referred-helpers referred-helpers
                   :aliases aliases :shape-aliases shape-aliases :imported-kinds imported-kinds
                   :active-canon active-canon :scope scope
                   :ns-how (:ns-how info) :ns-by (:ns-by info)})
         context (:context info)
         ctx (make-ctx st context extra-ns)
         helpers
         (try
           (run-limited file timeout-ms
                        (fn []
                          (doseq [{c :context names :names} imports]
                            (sci/create-ns c nil)
                            (when (or (seq names) (= 'vocab.sh c))
                              (sci/eval-string+ ctx (prelude c names) {:ns (sci/create-ns c nil)})))
                          (when (seq active-canon-rels)
                            (sci/eval-string+ ctx (canon-prelude active-canon-rels) {:ns (sci/create-ns context nil)}))
                          ;; `isa` is a kernel builtin (gate/builtin-relations): usable without
                          ;; declaring it, unless the file defines, refers or auto-resolves its own
                          ;; (owner, 2026-12-16: «agregalo entonces»)
                          (when (and (not vocab?)
                                     (not (contains? (:local-rels local-scan) "isa"))
                                     (not (contains? referred "isa"))
                                     (not (contains? (:auto-rels scoped) "isa"))
                                     (not (contains? (:ambiguous-rels scoped) "isa")))
                            (sci/eval-string+ ctx "(defmacro isa [& args] (kimun.declare.impl/expand-as 'isa &form &env args resolve))"
                                              {:ns (sci/create-ns context nil)}))
                          (doseq [[p-sym target-sym] (:implicit-aliases scoped)]
                            (sci/create-ns target-sym nil)
                            (sci/eval-string+ ctx (str "(clojure.core/alias '" p-sym " '" target-sym ")") {:ns (sci/create-ns context nil)}))
                          (doseq [[p cands] (:ambiguous-prefixes scoped)
                                  :when (not (contains? rel-by-ctx p))
                                  :let [pre-rels (into #{} (mapcat #(get rel-by-ctx %)) cands)]
                                  :when (seq pre-rels)]
                            (sci/eval-string+ ctx
                                              (resolve/ambiguous-prefix-prelude 'kimun.declare.impl/ambiguous-prefix p cands pre-rels)
                                              {:ns (sci/create-ns (symbol p) nil)}))
                          (let [ap (resolve/auto-rel-prelude 'kimun.declare.impl/expand-as 'kimun.declare.impl/ambiguous-name scoped)]
                            (when-not (str/blank? ap)
                              (sci/eval-string+ ctx ap {:ns (sci/create-ns context nil)})))
                          (sci/eval-string+ ctx (vocab-macros-src) {:ns (sci/create-ns context nil)})
                          ;; the whole text, ns form included, pinned to the context namespace; sci
                          ;; resolves the `:require`s against the macros and helpers defined in required namespaces
                          (sci/eval-string+ ctx (str text) {:ns (sci/create-ns context nil)})
                          (let [pubs (:val (sci/eval-string+ ctx (str "(ns-publics '" context ")") {:ns (sci/create-ns context nil)}))]
                            (into {}
                                  (keep (fn [[sym v]]
                                          (when (and (not (contains? gate/vocabulary-symbols sym))
                                                     (not (:macro (meta v)))
                                                     (fn? @v))
                                            [sym @v])))
                                  pubs))))
           (catch Throwable e (rethrow e file 1)))]
     (let [{:keys [relations props generated generated-sets readings types type-bindings plugins commands command-handlers views projections hooks store-namespace store-links]} @st
           recipes (reduce (fn [acc e] (if (some #(and (= (:path e) (:path %)) (identical? (:fn e) (:fn %))) acc) acc (conj acc e)))
                           [] generated)
           warnings (mapv (fn [nm] {:code :canon/shadowed :name nm :file file}) (:shadowed canon-info))]
       (check-locators! props)
       (with-meta
         (cond-> {:context (str context)
                  :relations relations
                  :propositions (mapv #(vary-meta % dissoc ::proposition) props)
                  :generated (mapv #(dissoc % :fn :name) recipes)
                  :readings (mapv #(select-keys % [:pattern :at :context]) readings)}
           (seq generated-sets)  (assoc :generated-sets (mapv #(dissoc % :path-fn :recipe :name) generated-sets))
           (seq types)           (assoc :types types)
           (seq type-bindings)   (assoc :type-bindings type-bindings)
           (seq plugins)         (assoc :plugins plugins)
           (seq commands)        (assoc :commands commands)
           (seq views)           (assoc :views views)
           (seq projections)     (assoc :projections projections)
           (seq hooks)           (assoc :hooks hooks)
           store-namespace       (assoc :store-namespace store-namespace)
           (seq store-links)     (assoc :store-links store-links)
           (seq warnings)        (assoc :warnings warnings))
         {::recipes recipes
          ::generated-sets generated-sets
          ::readers readings
          ::helpers helpers
          ::command-handlers command-handlers
          :command-handlers command-handlers})))))

(defn- check-generated-conflicts!
  "Raises `declare/generated-conflict` when two `generated` of the file results `results` name
   the same path with different recipes (at the second one; both positions in the data)."
  [results]
  (reduce (fn [seen {:keys [path at] f :fn :as e}]
            (if-let [prev (get seen path)]
              (if (identical? (:fn prev) f)
                seen
                (fail :declare/generated-conflict
                      (str (:file at) ":" (:line at) ": `" path "` already has another recipe, declared at " (:file (:at prev)) ":" (:line (:at prev)))
                      (:line at) {:file (:file at) :path path :positions [(:at prev) at]}))
              (assoc seen path e)))
          {} (mapcat #(::recipes (meta %)) results)))

(defn recipes
  "The recipes of the file results `results` (as `read-project` returns them): `[{:path :at {:file
   :line} :context :fn :name?}]` (`:name` the symbol of the recipe), one per path (the first declaration), in order. The functions travel
   only in the metadata of the results, never in their data."
  [results]
  (:out (reduce (fn [{:keys [seen] :as acc} e]
                  (if (contains? seen (:path e)) acc (-> acc (update :seen conj (:path e)) (update :out conj e))))
                {:seen #{} :out []} (mapcat #(::recipes (meta %)) results))))

(defn generated-sets
  "The generation-by-members sets of the file results `results`: `[{:pattern :at
   :context :path-fn :recipe :name?}]`, in order, functions included (they travel
   in metadata like the recipes'). Expansion against the project files is the
   caller's (ops `generate`), after the readings."
  [results]
  (vec (for [e (mapcat #(::generated-sets (meta %)) results)]
         (select-keys e [:pattern :at :context :path-fn :recipe :name]))))

(defn readers
  "The readers of the file results `results` (as `read-project` returns them), in order:
   `[{:pattern :at {:file :line} :context :fn}]`. Like the recipes, the functions travel only in
   the metadata of the results, never in their data (`:readings` of a result has no `:fn`)."
  [results]
  (vec (for [e (mapcat #(::readers (meta %)) results)] (select-keys e [:pattern :at :context :fn :ids?]))))

(defn command-handlers
  "Merged map of `\"plugin/command\" -> handler-fn` extracted from the metadata
   of evaluated file `results`."
  [results]
  (into {} (map #(or (::command-handlers (meta %)) (:command-handlers (meta %))) results)))

(defn collect
  "Runs `f` (a call of a reader, made AFTER its file finished evaluating) on a limited thread
   (`run-limited`, `timeout-ms`, attributed to `file`) and returns the propositions that the
   relation uses inside it emitted, `[p…]` without their return value (ignored); what `f`
   returns is dropped. Emissions do not go to the (closed) state of the file but to a sink of
   this call: the dynamic `*sink*`, which `run-limited` conveys to its thread, so a reader
   abandoned after a timeout can only write into a sink nobody reads. The shape of every
   `(at …)` it emitted is checked (`declare/bad-locator`). Raises what `f` raises. Every
   proposition emitted is `:how :observed` with `:by` `by` (`reading-by` of the reader,
   nil in the 3-arity)."
  ([file timeout-ms f] (collect file timeout-ms f nil))
  ([file timeout-ms f by]
  (let [sink (atom {:props [] :index {}})]
    (binding [*sink* sink *observer* by]
      (run-limited file timeout-ms f))
    (let [ps (:props @sink)]
      (check-locators! ps)
      (mapv #(vary-meta % dissoc ::proposition) ps)))))

(defn reading-by
  "The `:by` of what the reader `r` (an entry of `readers`) emits: `\"reading <file>:<line>\"`,
   the position of its `(reading …)` declaration (principle 4: the author of an action is
   whoever declared the rule)."
  [r]
  (str "reading " (:file (:at r)) ":" (:line (:at r))))

(defn- scan-vocab-relations
  "Collects relation signatures `{r-str {:doc :kind}}` declared at top level of a
   `vocab.*` file without evaluating its body forms."
  [text]
  (let [scan-ctx (sci/init {:readers literal/tag-reader})
        rdr (sci/reader (str text))
        eof (Object.)]
    (loop [rels {}]
      (let [form (sci/parse-next scan-ctx rdr {:eof eof})]
        (if (identical? form eof)
          rels
          (if (and (seq? form) (= 'relation (first form)) (symbol? (second form)))
            (let [[_ r doc opts] form
                  k (if (and (map? opts) (contains? opts :kind)) (:kind opts) :property)]
              (recur (assoc rels (str r) {:doc doc :kind k})))
            (recur rels)))))))

(defn- resolve-all-entries
  "Checks duplicate contexts among `scanned` and transitively loads any missing
   `vocab.*` dependencies (including `vocab.canon` when bare canonical names are
   used) from classpath resources. Returns `{:by-ctx :vocab :user}`."
  [scanned]
  (let [init-by-ctx (reduce (fn [m {:keys [file info] :as f}]
                              (if-let [other (get m (:context info))]
                                (fail :declare/duplicate-context
                                      (str file ":" (:line info) ": context `" (:context info) "` is also defined in " (:file other))
                                      (:line info) {:file file :other (:file other) :context (str (:context info))})
                                (assoc m (:context info) f)))
                            {} scanned)
        canon-needed? (some (fn [{:keys [text info]}]
                              (when-not (gate/vocab-context? (:context info))
                                (:uses-canon? (gate/scan-canon-usage text))))
                            scanned)
        seed-reqs (cond-> (into [] (mapcat #(map :context (get-in % [:info :requires]))) scanned)
                    canon-needed? (conj 'vocab.canon))
        all-by-ctx (loop [m init-by-ctx
                          q seed-reqs]
                     (if (empty? q)
                       m
                       (let [req (peek q)
                             q' (pop q)]
                         (if (contains? m req)
                           (recur m q')
                           (if-let [{:keys [file text]} (gate/load-vocab-source req)]
                             (let [info (scan text file)
                                   entry {:file file :text text :info info}]
                               (recur (assoc m req entry)
                                      (into q' (map :context (:requires info)))))
                             (recur m q'))))))]
    (doseq [{:keys [file info]} (vals all-by-ctx), {:keys [context line]} (:requires info)]
      (when-not (contains? all-by-ctx context)
        (fail :declare/unknown-context
              (str file ":" line ": required context `" context "` is not defined by any declaration file of this set")
              line {:file file :context (str context)})))
    {:by-ctx all-by-ctx
     :vocab (->> (vals all-by-ctx) (filter #(gate/vocab-context? (get-in % [:info :context]))) (sort-by #(str (get-in % [:info :context]))) vec)
     :user (vec (remove #(gate/vocab-context? (get-in % [:info :context])) scanned))}))

(defn- order-user
  "Topological order of non-vocab entries `user-entries`, detecting `require-cycle`
   among user contexts while treating `vocab.*` contexts as already resolved."
  [by-ctx user-entries]
  (letfn [(visit [{:keys [seen] :as acc} path {:keys [file info] :as f}]
            (let [c (:context info)]
              (cond
                (gate/vocab-context? c) acc
                (contains? seen c) acc
                (some #{c} path)
                (let [cyc (conj (vec (drop-while #(not= % c) path)) c)]
                  (fail :declare/require-cycle
                        (str file ":" (:line info) ": contexts require each other: " (str/join " -> " cyc))
                        (:line info) {:file file :cycle (mapv str cyc)}))
                :else
                (let [acc' (reduce (fn [a {:keys [context]}]
                                     (if (gate/vocab-context? context)
                                       a
                                       (visit a (conj path c) (get by-ctx context))))
                                   acc (:requires info))]
                  (-> acc' (update :seen conj c) (update :out conj f))))))]
    (:out (reduce #(visit %1 [] %2) {:seen #{} :out []} user-entries))))

(defn- build-imports
  "Builds `imports` (with `::helpers` metadata) for evaluating `info` from `acc`,
   `by-ctx`, and Phase-1 `vocab-sigs`."
  [acc by-ctx vocab-sigs file info]
  (let [dep-rels (fn [ctx]
                   (or (not-empty (:relations (get acc ctx)))
                       (get vocab-sigs ctx {})))
        imports (mapv (fn [{:keys [context refer line]}]
                        (let [dep (get acc context)
                              rels (dep-rels context)
                              names (vec (keys rels))
                              terms (if dep
                                      (resolve/defined-terms-of (str context) dep)
                                      (set names))
                              rel-kinds (into {} (map (fn [[k v]] [k (or (:kind v) :property)])) rels)
                              dep-helpers (::helpers (meta dep))
                              default-prefix (get-in by-ctx [context :info :default-prefix])]
                          (doseq [r refer]
                            (when-not (or (some #{(str r)} names)
                                          (and (= 'vocab.sh context) (= 'NodeShape r))
                                          (contains? dep-helpers r))
                              (fail :declare/unknown-relation
                                    (str file ":" line ": context `" context "` does not define a relation `" r "`")
                                    line {:file file :context (str context) :relation (str r)})))
                          (cond-> {:context context :names names :terms terms :rel-kinds rel-kinds :refer refer}
                            default-prefix (assoc :default-prefix default-prefix))))
                      (:requires info))
        helpers-by-ctx (into {}
                             (keep (fn [{:keys [context]}]
                                     (let [dep (get acc context)
                                           hs (::helpers (meta dep))]
                                       (when (or (seq hs)
                                                 (seq (:types dep))
                                                 (seq (:plugins dep))
                                                 (seq (:commands dep)))
                                         [context (or hs {})]))))
                             (:requires info))]
    (with-meta imports {::helpers helpers-by-ctx})))

(def ^:private max-eval-cache-entries
  "Maximum number of entries retained in `eval-cache*`."
  512)

(def eval-cache*
  "Bounded in-memory cache of evaluated declaration files keyed by
   `[file text-digest dep-keys canon-kinds timeout-ms]`."
  (atom {}))

(defn clear-eval-cache!
  "Clears the in-memory declaration evaluation cache (`eval-cache*`)."
  []
  (reset! eval-cache* {}))

(defn- eval-cache-get
  "Fetches a cached evaluation entry for `k` from `cache-atom` if present."
  [cache-atom k]
  (when cache-atom
    (get @cache-atom k)))

(defn- eval-cache-put!
  "Stores `v` under `k` in bounded `cache-atom`."
  [cache-atom k v]
  (when cache-atom
    (swap! cache-atom
           (fn [m]
             (let [m' (if (>= (count m) max-eval-cache-entries)
                        (dissoc m (first (keys m)))
                        m)]
               (assoc m' k v)))))
  v)

(defn- transitive-closure
  "Computes transitive closure over `adj` map `{node -> seq-of-nodes}` starting from `seeds`."
  [adj seeds]
  (loop [seen (set seeds)
         q (vec seeds)]
    (if (empty? q)
      seen
      (let [cur (peek q)
            q' (pop q)
            nbrs (remove seen (get adj cur))]
        (recur (into seen nbrs) (into q' nbrs))))))

(defn- evaluate-seq
  "Evaluates `eval-seq` in topological order using `eval-cache` (when supplied or
   using `eval-cache*` for `host-default/host`), returning `{:results-by-ctx :dep-keys}`."
  [host by-ctx vocab-sigs eval-seq canon-kinds timeout-ms cache-atom]
  (reduce
   (fn [{:keys [results-by-ctx dep-keys]} {:keys [file text info]}]
     (let [ctx (:context info)
           vocab? (gate/vocab-context? ctx)
           req-keys (into {}
                          (for [{rc :context} (:requires info)]
                            [rc (get dep-keys rc)]))
           text-dig (canon/digest host text)
           ckey (when cache-atom
                  [file text-dig req-keys (when-not vocab? canon-kinds) timeout-ms])
           cached (when ckey (eval-cache-get cache-atom ckey))
           res (or cached
                   (let [imports (build-imports results-by-ctx by-ctx vocab-sigs file info)
                         evaluated (assoc (evaluate-file host text file info imports timeout-ms {:canon-kinds canon-kinds})
                                          :file file)]
                     (when ckey
                       (eval-cache-put! cache-atom ckey evaluated))
                     evaluated))
           entry-dig (or ckey [file text-dig req-keys])]
       {:results-by-ctx (assoc results-by-ctx ctx res)
        :dep-keys (assoc dep-keys ctx entry-dig)}))
   {:results-by-ctx {} :dep-keys {}}
   eval-seq))

(defn read-project
  "Evaluates a set of declaration files `[{:file name :text text} …]` as one
   project: a file may `(:require [other :refer [relation …]])` or
   `[other :as o]` (`o/relation`) contexts defined by other files of the SAME
   set or compiled `vocab.*` contexts on the classpath; user contexts are
   evaluated in dependency order, each once. RELATIONS and public `fn?` helpers
   (a `defn` or a `fn`) are imported; other `def`s are not. A use of an imported
   relation stores `:r` as `\"defining-context/name\"`. Returns, in input order,
   `[{:file :context :relations :propositions}]`. Declared errors (all with
   `:file` and `:line`): those of `read-declarations` and
   `declare/duplicate-context`, `declare/unknown-context`,
   `declare/require-cycle`, `declare/unknown-relation`, `declare/relation-conflict`
   (an own relation named like one imported with `:refer`), `declare/reserved-context`,
   `declare/timeout`. `host` defaults to the standard host; `opts` accepts
   `{:timeout-ms n :eval-cache atom-or-false}`, `:timeout-ms` being the limit for
   EACH file (default `default-timeout-ms`)."
  ([files] (read-project host-default/host files {}))
  ([host files] (read-project host files {}))
  ([host files {:keys [timeout-ms eval-cache] :or {timeout-ms default-timeout-ms}}]
   (let [cache-atom (cond
                      (true? eval-cache) eval-cache*
                      (some? eval-cache) (when-not (false? eval-cache) eval-cache)
                      :else nil)
         scanned (mapv (fn [{:keys [file text]}] {:file file :text text :info (scan text file)}) files)
         {:keys [by-ctx vocab user]} (resolve-all-entries scanned)
         vocab-sigs (into {} (map (fn [{:keys [text info]}]
                                    [(:context info) (scan-vocab-relations text)]))
                          vocab)
         eval-seq (concat vocab (order-user by-ctx user))
         canon-kinds (into {} (map (fn [[k v]] [k (or (:kind v) :property)])) (get vocab-sigs 'vocab.canon {}))
         {:keys [results-by-ctx]} (evaluate-seq host by-ctx vocab-sigs eval-seq canon-kinds timeout-ms cache-atom)]
     (let [out (mapv #(get results-by-ctx (get-in % [:info :context])) scanned)
           sns (keep :store-namespace out)]
       (when (> (count sns) 1)
         (let [first-sn (first sns)
               second-sn (second sns)]
           (fail :declare/duplicate-namespace
                 (str (:file (:at second-sn)) ":" (:line (:at second-sn))
                      ": duplicate `store-namespace` `" (:prefix second-sn) "` (already declared `" (:prefix first-sn) "` at " (:file (:at first-sn)) ")")
                 (:line (:at second-sn)) {:existing first-sn :duplicate second-sn})))
       (check-generated-conflicts! out)
       out))))

(defn read-project-affected
  "Evaluates only the contexts of `files` affected by `changed-files` (the
   changed files themselves, their transitive `:require` dependencies, and any
   contexts that transitively `:require` them), while still checking header/context
   uniqueness, unknown contexts, and cycles across the whole `files` set.
   Returns `{:results [res-for-changed-in-order ...] :affected-files #{...}}`.
   Falls back to full conflict checking if any changed result declares
   `:store-namespace` or `:generated`."
  ([files changed-files] (read-project-affected host-default/host files changed-files {}))
  ([host files changed-files] (read-project-affected host files changed-files {}))
  ([host files changed-files {:keys [timeout-ms eval-cache] :or {timeout-ms default-timeout-ms}}]
   (let [cache-atom (cond
                      (true? eval-cache) eval-cache*
                      (some? eval-cache) (when-not (false? eval-cache) eval-cache)
                      :else nil)
         changed-set (set changed-files)
         scanned (mapv (fn [{:keys [file text]}] {:file file :text text :info (scan text file)}) files)
         {:keys [by-ctx vocab user]} (resolve-all-entries scanned)
         ordered-user (order-user by-ctx user)
         vocab-sigs (into {} (map (fn [{:keys [text info]}]
                                    [(:context info) (scan-vocab-relations text)]))
                          vocab)
         canon-kinds (into {} (map (fn [[k v]] [k (or (:kind v) :property)])) (get vocab-sigs 'vocab.canon {}))
         target-ctxs (into #{}
                           (comp (filter #(contains? changed-set (:file %)))
                                 (map #(get-in % [:info :context])))
                           scanned)
         req-adj (into {}
                       (for [[c {:keys [info]}] by-ctx]
                         [c (mapv :context (:requires info))]))
         rev-adj (reduce (fn [m [c reqs]]
                           (reduce (fn [m2 r] (update m2 r (fnil conj #{}) c)) m reqs))
                         {} req-adj)
         downstream (transitive-closure rev-adj target-ctxs)
         needed (transitive-closure req-adj (into target-ctxs downstream))
         all-seq (concat vocab ordered-user)
         affected-seq (filterv #(contains? needed (get-in % [:info :context])) all-seq)
         {:keys [results-by-ctx]} (evaluate-seq host by-ctx vocab-sigs affected-seq canon-kinds timeout-ms cache-atom)
         scanned-by-file (into {} (map (fn [e] [(:file e) e])) scanned)
         target-results (mapv #(get results-by-ctx (get-in (get scanned-by-file %) [:info :context])) changed-files)
         needs-global-check? (some #(or (:store-namespace %) (seq (:generated %))) target-results)]
     (when needs-global-check?
       (let [full-by-ctx (:results-by-ctx (evaluate-seq host by-ctx vocab-sigs all-seq canon-kinds timeout-ms cache-atom))
             out (mapv #(get full-by-ctx (get-in % [:info :context])) scanned)
             sns (keep :store-namespace out)]
         (when (> (count sns) 1)
           (let [first-sn (first sns)
                 second-sn (second sns)]
             (fail :declare/duplicate-namespace
                   (str (:file (:at second-sn)) ":" (:line (:at second-sn))
                        ": duplicate `store-namespace` `" (:prefix second-sn) "` (already declared `" (:prefix first-sn) "` at " (:file (:at first-sn)) ")")
                   (:line (:at second-sn)) {:existing first-sn :duplicate second-sn})))
         (check-generated-conflicts! out)))
     {:results target-results
      :affected-files (into #{} (map :file) affected-seq)})))

(defn- exported-signature
  "Exported surface of an evaluated declaration result that downstream `:require`
   dependents can observe."
  [res]
  (when res
    [(:context res)
     (:relations res)
     (set (keys (::helpers (meta res))))
     (:types res)
     (:plugins res)
     (:commands res)]))

(defn- check-local-cycle!
  "Detects any `:require` cycle reachable from `start-ctx` over `req-adj`."
  [start-ctx file line req-adj]
  (letfn [(dfs [path c]
            (cond
              (gate/vocab-context? c) nil
              (some #{c} path)
              (let [cyc (conj (vec (drop-while #(not= % c) path)) c)]
                (fail :declare/require-cycle
                      (str file ":" line ": contexts require each other: " (str/join " -> " cyc))
                      line {:file file :cycle (mapv str cyc)}))
              :else
              (doseq [dep (get req-adj c)]
                (dfs (conj path c) dep))))]
    (dfs [] start-ctx)))

(defn- topo-subset
  "Topological ordering of `ctx-set` following dependencies in `req-adj`."
  [ctx-set req-adj]
  (letfn [(visit [{:keys [seen] :as acc} c]
            (if (or (contains? seen c) (not (contains? ctx-set c)))
              acc
              (let [acc' (reduce visit acc (get req-adj c))]
                (-> acc' (update :seen conj c) (update :out conj c)))))]
    (:out (reduce visit {:seen #{} :out []} (sort ctx-set)))))

(defn build-decl-graph
  "Evaluates `files` (`[{:file :text} ...]`) and indexes the project's
   declaration dependency graph for O(1) context/conflict lookups and local
   incremental validation via `validate-file-in-graph`."
  ([files] (build-decl-graph host-default/host files {}))
  ([host files] (build-decl-graph host files {}))
  ([host files {:keys [timeout-ms eval-cache] :or {timeout-ms default-timeout-ms}}]
   (let [cache-atom (cond
                      (true? eval-cache) eval-cache*
                      (some? eval-cache) (when-not (false? eval-cache) eval-cache)
                      :else nil)
         scanned (mapv (fn [{:keys [file text]}] {:file file :text text :info (scan text file)}) files)
         {:keys [by-ctx vocab user]} (resolve-all-entries scanned)
         vocab-sigs (into {} (map (fn [{:keys [text info]}]
                                    [(:context info) (scan-vocab-relations text)]))
                          vocab)
         ordered-user (order-user by-ctx user)
         eval-seq (concat vocab ordered-user)
         canon-kinds (into {} (map (fn [[k v]] [k (or (:kind v) :property)])) (get vocab-sigs 'vocab.canon {}))
         {:keys [results-by-ctx dep-keys]} (evaluate-seq host by-ctx vocab-sigs eval-seq canon-kinds timeout-ms cache-atom)
         out (mapv #(get results-by-ctx (get-in % [:info :context])) scanned)
         sns (keep :store-namespace out)]
     (when (> (count sns) 1)
       (let [first-sn (first sns)
             second-sn (second sns)]
         (fail :declare/duplicate-namespace
               (str (:file (:at second-sn)) ":" (:line (:at second-sn))
                    ": duplicate `store-namespace` `" (:prefix second-sn) "` (already declared `" (:prefix first-sn) "` at " (:file (:at first-sn)) ")")
               (:line (:at second-sn)) {:existing first-sn :duplicate second-sn})))
     (check-generated-conflicts! out)
     (let [files-map (into {}
                           (for [{:keys [file text info]} user
                                 :let [c (:context info)
                                       res (get results-by-ctx c)]]
                             [file {:file file :text text :info info :result res}]))
           ctx->file (into {}
                           (for [[rel {:keys [info]}] files-map]
                             [(:context info) rel]))
           vocab-by-ctx (into {}
                              (for [{:keys [file text info]} vocab
                                    :let [c (:context info)
                                          res (get results-by-ctx c)]]
                                [c {:file file :text text :info info :result res}]))
           req-adj (into {}
                         (for [[rel {:keys [info]}] files-map]
                           [(:context info) (into #{} (map :context) (:requires info))]))
           rev-adj (reduce (fn [m [c reqs]]
                             (reduce (fn [m2 r] (update m2 r (fnil conj #{}) c)) m reqs))
                           {} req-adj)
           store-namespaces (into {}
                                  (keep (fn [[rel {:keys [result]}]]
                                          (when-let [sn (:store-namespace result)]
                                            [rel sn])))
                                  files-map)
           generated-paths (into {}
                                 (for [[rel {:keys [result]}] files-map
                                       e (::recipes (meta result))]
                                   [(:path e) {:file rel :entry e}]))]
       {:files files-map
        :ctx->file ctx->file
        :vocab-by-ctx vocab-by-ctx
        :vocab-sigs vocab-sigs
        :canon-kinds canon-kinds
        :dep-keys dep-keys
        :req-adj req-adj
        :rev-adj rev-adj
        :store-namespaces store-namespaces
        :generated-paths generated-paths}))))

(defn validate-file-in-graph
  "Validates and evaluates `new-text` for declaration file `rel` locally against
   `graph` (from `build-decl-graph`), touching ONLY `rel`, its upstream `:requires`
   from `graph`, and (if `rel`'s exported signature changed) its downstream
   dependents. Never reads or scans unrelated files. Returns
   `{:before :after :affected-files :graph}`."
  ([graph rel new-text] (validate-file-in-graph host-default/host graph rel new-text {}))
  ([host graph rel new-text] (validate-file-in-graph host graph rel new-text {}))
  ([host graph rel new-text {:keys [timeout-ms eval-cache] :or {timeout-ms default-timeout-ms}}]
   (let [cache-atom (cond
                      (true? eval-cache) eval-cache*
                      (some? eval-cache) (when-not (false? eval-cache) eval-cache)
                      :else nil)
         new-info (scan new-text rel)
         new-ctx (:context new-info)
         old-entry (get-in graph [:files rel])
         old-ctx (get-in old-entry [:info :context])
         before-res (:result old-entry)
         existing-file (get-in graph [:ctx->file new-ctx])]
     (when (and existing-file (not= existing-file rel))
       (fail :declare/duplicate-context
             (str rel ":" (:line new-info) ": context `" new-ctx "` is also defined in " existing-file)
             (:line new-info) {:file rel :other existing-file :context (str new-ctx)}))
     (when (and old-ctx (not= old-ctx new-ctx))
       (when-let [dep-ctx (first (sort (get-in graph [:rev-adj old-ctx])))]
         (let [dep-rel (get-in graph [:ctx->file dep-ctx])
               dep-line (or (some #(when (= old-ctx (:context %)) (:line %))
                                  (get-in graph [:files dep-rel :info :requires]))
                            1)]
           (fail :declare/unknown-context
                 (str dep-rel ":" dep-line ": required context `" old-ctx "` is not defined by any declaration file of this set")
                 dep-line {:file dep-rel :context (str old-ctx)}))))
     (let [ctx->file' (cond-> (:ctx->file graph)
                        (and old-ctx (not= old-ctx new-ctx)) (dissoc old-ctx)
                        true (assoc new-ctx rel))
           canon-needed? (and (not (gate/vocab-context? new-ctx))
                              (:uses-canon? (gate/scan-canon-usage new-text)))
           req-specs (cond-> (vec (:requires new-info))
                       (and canon-needed? (not (some #(= 'vocab.canon (:context %)) (:requires new-info))))
                       (conj {:context 'vocab.canon :line (:line new-info)}))
           ;; Load any new vocab.* contexts transitively if needed
           {:keys [vocab-by-ctx vocab-sigs canon-kinds new-vocab-seq]}
           (loop [vb (:vocab-by-ctx graph)
                  vs (:vocab-sigs graph)
                  ck (:canon-kinds graph)
                  new-vs []
                  q (mapv (fn [{c :context ln :line}] [c rel ln]) req-specs)]
             (if (empty? q)
               {:vocab-by-ctx vb :vocab-sigs vs :canon-kinds ck :new-vocab-seq new-vs}
               (let [[req-c src-file src-line] (peek q)
                     q' (pop q)]
                 (cond
                   (or (contains? ctx->file' req-c) (contains? vb req-c))
                   (recur vb vs ck new-vs q')

                   (gate/vocab-context? req-c)
                   (if-let [{vfile :file vtext :text} (gate/load-vocab-source req-c)]
                     (let [vinfo (scan vtext vfile)
                           vsig (scan-vocab-relations vtext)
                           vs' (assoc vs req-c vsig)
                           ck' (if (= 'vocab.canon req-c)
                                 (into {} (map (fn [[k v]] [k (or (:kind v) :property)])) vsig)
                                 ck)
                           ventry {:file vfile :text vtext :info vinfo}
                           vb' (assoc vb req-c ventry)]
                       (recur vb' vs' ck' (conj new-vs ventry)
                              (into q' (map (fn [{c :context ln :line}] [c vfile ln]) (:requires vinfo)))))
                     (fail :declare/unknown-context
                           (str src-file ":" src-line ": required context `" req-c "` is not defined by any declaration file of this set")
                           src-line {:file src-file :context (str req-c)}))

                   :else
                   (fail :declare/unknown-context
                         (str src-file ":" src-line ": required context `" req-c "` is not defined by any declaration file of this set")
                         src-line {:file src-file :context (str req-c)})))))
           new-reqs (into #{} (map :context) (:requires new-info))
           old-reqs (get-in graph [:req-adj old-ctx] #{})
           req-adj' (cond-> (:req-adj graph)
                      (and old-ctx (not= old-ctx new-ctx)) (dissoc old-ctx)
                      true (assoc new-ctx new-reqs))
           _ (check-local-cycle! new-ctx rel (:line new-info) req-adj')
           rev-adj' (let [r1 (reduce (fn [m dep] (update m dep disj old-ctx))
                                     (:rev-adj graph) old-reqs)]
                      (reduce (fn [m dep] (update m dep (fnil conj #{}) new-ctx))
                              r1 new-reqs))
           ;; Build evaluation seed with existing upstream & vocab results
           acc0 (merge (into {} (for [[c {:keys [result]}] vocab-by-ctx :when result] [c result]))
                       (into {} (for [[_ {:keys [info result]}] (:files graph)
                                      :when (and result (not= (:context info) old-ctx))]
                                  [(:context info) result])))
           by-ctx0 (merge vocab-by-ctx
                          (into {} (for [[_ {:keys [file text info]}] (:files graph)
                                         :when (not= (:context info) old-ctx)]
                                     [(:context info) {:file file :text text :info info}]))
                          {new-ctx {:file rel :text new-text :info new-info}})
           dep-keys0 (or (:dep-keys graph) {})
           eval-vocab (reduce
                       (fn [{:keys [acc dk]} {:keys [file text info]}]
                         (let [c (:context info)
                               rks (into {} (for [{rc :context} (:requires info)] [rc (get dk rc)]))
                               td (canon/digest host text)
                               ck (when cache-atom [file td rks nil timeout-ms])
                               res (or (when ck (eval-cache-get cache-atom ck))
                                       (let [imports (build-imports acc by-ctx0 vocab-sigs file info)
                                             ev (assoc (evaluate-file host text file info imports timeout-ms {:canon-kinds canon-kinds})
                                                       :file file)]
                                         (when ck (eval-cache-put! cache-atom ck ev))
                                         ev))]
                           {:acc (assoc acc c res) :dk (assoc dk c (or ck [file td rks]))}))
                       {:acc acc0 :dk dep-keys0}
                       new-vocab-seq)
           acc1 (:acc eval-vocab)
           dk1 (:dk eval-vocab)
           eval-one (fn [{:keys [acc dk]} {:keys [file text info]}]
                      (let [c (:context info)
                            rks (into {} (for [{rc :context} (:requires info)] [rc (get dk rc)]))
                            td (canon/digest host text)
                            ck (when cache-atom [file td rks canon-kinds timeout-ms])
                            res (or (when ck (eval-cache-get cache-atom ck))
                                    (let [imports (build-imports acc by-ctx0 vocab-sigs file info)
                                          ev (assoc (evaluate-file host text file info imports timeout-ms {:canon-kinds canon-kinds})
                                                    :file file)]
                                      (when ck (eval-cache-put! cache-atom ck ev))
                                      ev))]
                        {:acc (assoc acc c res) :dk (assoc dk c (or ck [file td rks]))}))
           step-rel (eval-one {:acc acc1 :dk dk1} {:file rel :text new-text :info new-info})
           after-res (get (:acc step-rel) new-ctx)
           sig-changed? (or (nil? before-res)
                            (not= (exported-signature before-res) (exported-signature after-res)))
           downstream-ctxs (if sig-changed?
                             (disj (transitive-closure rev-adj' [new-ctx]) new-ctx)
                             #{})
           ordered-down (when (seq downstream-ctxs)
                          (filterv downstream-ctxs (topo-subset downstream-ctxs req-adj')))
           final-eval (reduce (fn [st c]
                                (let [frel (get ctx->file' c)
                                      {:keys [text info]} (get-in graph [:files frel])]
                                  (eval-one st {:file frel :text text :info info})))
                              step-rel
                              ordered-down)]
       (when-let [sn (:store-namespace after-res)]
         (when-let [[other-rel other-sn] (first (dissoc (:store-namespaces graph) rel))]
           (fail :declare/duplicate-namespace
                 (str rel ":" (:line (:at sn))
                      ": duplicate `store-namespace` `" (:prefix sn) "` (already declared `" (:prefix other-sn) "` at " other-rel ")")
                 (:line (:at sn)) {:existing other-sn :duplicate sn})))
       (doseq [e (::recipes (meta after-res))]
         (when-let [prev (get-in graph [:generated-paths (:path e)])]
           (when (and (not= (:file prev) rel)
                      (not (identical? (:fn (:entry prev)) (:fn e))))
             (let [at (:at e)
                   pat (:at (:entry prev))]
               (fail :declare/generated-conflict
                     (str (:file at) ":" (:line at) ": `" (:path e) "` already has another recipe, declared at " (:file pat) ":" (:line pat))
                     (:line at) {:file (:file at) :path (:path e) :positions [pat at]})))))
       (let [files1 (assoc (:files graph) rel {:file rel :text new-text :info new-info :result after-res})
             files2 (reduce (fn [m c]
                              (let [frel (get ctx->file' c)]
                                (assoc-in m [frel :result] (get (:acc final-eval) c))))
                            files1 ordered-down)
             vocab-by-ctx2 (reduce (fn [m {:keys [info] :as ve}]
                                     (let [c (:context info)]
                                       (assoc m c (assoc ve :result (get (:acc eval-vocab) c)))))
                                   vocab-by-ctx new-vocab-seq)
             sn2 (if-let [sn (:store-namespace after-res)]
                   (assoc (:store-namespaces graph) rel sn)
                   (dissoc (:store-namespaces graph) rel))
             gp1 (into {} (remove (fn [[_ v]] (= rel (:file v)))) (:generated-paths graph))
             gp2 (into gp1 (for [e (::recipes (meta after-res))]
                             [(:path e) {:file rel :entry e}]))
             updated-graph (assoc graph
                                  :files files2
                                  :ctx->file ctx->file'
                                  :vocab-by-ctx vocab-by-ctx2
                                  :vocab-sigs vocab-sigs
                                  :canon-kinds canon-kinds
                                  :dep-keys (:dk final-eval)
                                  :req-adj req-adj'
                                  :rev-adj rev-adj'
                                  :store-namespaces sn2
                                  :generated-paths gp2)
             affected (into #{rel} (map #(get ctx->file' %)) ordered-down)]
         {:before before-res
          :after after-res
          :affected-files affected
          :graph updated-graph})))))

(defn read-project-tolerant
  "Evaluates `files` (`[{:file :text} ...]`) in dependency order like
   `read-project`, isolating broken files (syntax, header, unknown/cyclic
   require, evaluation error) and their transitive `:require` dependents without
   aborting healthy siblings. Returns `{:results [...] :errors [...] :broken-files #{...}}`."
  ([files] (read-project-tolerant host-default/host files {}))
  ([host files] (read-project-tolerant host files {}))
  ([host files {:keys [timeout-ms] :or {timeout-ms default-timeout-ms}}]
   (let [{:keys [by-ctx vocab ordered-user errors broken-files]}
         (gate/plan-tolerant-sources files scan)
         vocab-sigs (into {} (map (fn [{:keys [text info]}]
                                    [(:context info)
                                     (try (scan-vocab-relations text)
                                          (catch Throwable _ {}))]))
                          vocab)
         canon-kinds (into {} (map (fn [[k v]] [k (or (:kind v) :property)])) (get vocab-sigs 'vocab.canon {}))
         vocab-step (reduce (fn [{:keys [acc failed errs]} {:keys [file text info]}]
                              (let [c (:context info)]
                                (try
                                  (let [imports (build-imports acc by-ctx vocab-sigs file info)
                                        res (assoc (evaluate-file host text file info imports timeout-ms {:canon-kinds canon-kinds})
                                                   :file file)]
                                    {:acc (assoc acc c res) :failed failed :errs errs})
                                  (catch Throwable t
                                    {:acc acc
                                     :failed (conj failed c)
                                     :errs (conj errs (gate/ex->decl-error file t))}))))
                            {:acc {} :failed #{} :errs (vec errors)}
                            vocab)
         user-step (reduce (fn [{:keys [acc failed errs broken]} {:keys [file text info]}]
                             (let [c (:context info)
                                   blocked (first (filter #(contains? failed (:context %)) (:requires info)))]
                               (if blocked
                                 (let [dep-c (:context blocked)]
                                   {:acc acc
                                    :failed (conj failed c)
                                    :errs (conj errs {:kind :declare/blocked-by-dependency
                                                      :file file
                                                      :line (or (:line blocked) (:line info) 0)
                                                      :blocked-by (str dep-c)
                                                      :message (str file ":" (or (:line blocked) (:line info) 0)
                                                                    ": skipped because required context `" dep-c "` failed")
                                                      :data {:file file :context (str dep-c)}})
                                    :broken (conj broken file)})
                                 (try
                                   (let [imports (build-imports acc by-ctx vocab-sigs file info)
                                         res (assoc (evaluate-file host text file info imports timeout-ms {:canon-kinds canon-kinds})
                                                    :file file)]
                                     {:acc (assoc acc c res) :failed failed :errs errs :broken broken})
                                   (catch Throwable t
                                     {:acc acc
                                      :failed (conj failed c)
                                      :errs (conj errs (gate/ex->decl-error file t))
                                      :broken (conj broken file)})))))
                           {:acc (:acc vocab-step)
                            :failed (:failed vocab-step)
                            :errs (:errs vocab-step)
                            :broken (set broken-files)}
                           ordered-user)
         by-file (into {} (keep (fn [[_ v]] (when (:file v) [(:file v) v]))) (:acc user-step))
         ordered-results (vec (keep #(get by-file (:file %)) files))]
     {:results ordered-results
      :errors (:errs user-step)
      :broken-files (:broken user-step)})))

(defn header-of
  "`{:context \"c\" :requires [\"other\" …]}` of the declaration file `text` (named `file`): its
   `ns` form read, nothing evaluated. Raises the declared errors of reading (`syntax`,
   `no-context`, `ns-clauses`, `reserved-context`)."
  [text file]
  (let [{:keys [context requires]} (scan text file)]
    {:context (str context) :requires (mapv (comp str :context) requires)}))

(defn count-forms
  "How many top-level forms the Clojure `text` has, read with the reader of the evaluator; a
   text that does not read is `declare/syntax` (`file` and the line in the data)."
  [text file]
  (let [ctx (sci/init {:readers literal/tag-reader})
        rdr (sci/reader (str text))
        eof (Object.)]
    (loop [n 0]
      (let [f (try (sci/parse-next ctx rdr {:eof eof})
                   (catch Exception e
                     (syntax-error e file rdr)))]
        (if (identical? f eof) n (recur (inc n)))))))

(defn- line-start-offsets
  "Returns a vector mapping 0-based line index to starting char offset in `s`."
  [^String s]
  (let [n (count s)]
    (loop [i 0 acc [0]]
      (if (>= i n)
        acc
        (if (= \newline (.charAt s i))
          (recur (inc i) (conj acc (inc i)))
          (recur (inc i) acc))))))

(defn strip-matching-form
  "Removes the last top-level form in `text` structurally equal to `form-str`
   (ignoring Clojure metadata like `^{:by ... :at ...}`), preserving surrounding
   comments and formatting. Returns nil when no matching top-level form exists."
  [text form-str file]
  (let [ctx (sci/init {:readers literal/tag-reader})
        target-rdr (sci/reader (str form-str))
        eof (Object.)
        target (try (let [f (sci/parse-next ctx target-rdr {:eof eof})]
                      (when (and (not (identical? f eof))
                                 (identical? (sci/parse-next ctx target-rdr {:eof eof}) eof))
                        f))
                    (catch Exception _ nil))]
    (when (some? target)
      (let [rdr (sci/reader (str text))
            last-match (loop [best nil]
                         (let [f (try (sci/parse-next ctx rdr {:eof eof})
                                      (catch Exception e
                                        (syntax-error e file rdr)))]
                           (if (identical? f eof)
                             best
                             (let [span (when (and (instance? clojure.lang.IObj f) (= target f))
                                          (let [{:keys [line column]} (meta f)]
                                            (when (and line column)
                                              {:line line
                                               :col column
                                               :end-line (sci/get-line-number rdr)
                                               :end-col (sci/get-column-number rdr)})))]
                               (recur (or span best))))))]
        (when-let [{:keys [line col end-line end-col]} last-match]
          (let [offsets (line-start-offsets text)
                s-len (count text)
                start (+ (nth offsets (dec line)) (dec col))
                end (+ (nth offsets (dec end-line)) (dec end-col))
                l-start (nth offsets (dec line))
                next-nl (.indexOf ^String text (int \newline) (int end))
                l-end (if (neg? next-nl) s-len (inc next-nl))
                before-on-line (subs text l-start start)
                after-on-line (subs text end (if (neg? next-nl) s-len next-nl))]
            (if (and (str/blank? before-on-line) (str/blank? after-on-line))
              (str (subs text 0 l-start) (subs text l-end))
              (let [trim-end (if (and (< end s-len) (= \space (.charAt ^String text end)))
                               (inc end)
                               end)]
                (str (subs text 0 start) (subs text trim-end))))))))))

(defn authored
  "The text of the declaration form `form-str` signed by `by` at the instant text `at`:
   `^{:by \"by\" :at \"at\"} form` on one line, the metadata the evaluator reads as the author
   (principle 6). Every entry that writes a declaration for someone signs it this way. With
   `note` `{:reason s :replaces id}` (either key), `^{:by … :at … :reason \"s\" :replaces
   \"id\"} form`: why it was written and what it stands in for (principle 7). A
   `:probability` in `note` (a model's, when its contribution is accepted alone) is
   written last, `:probability 0.93`."
  ([form-str by at] (authored form-str by at nil))
  ([form-str by at {:keys [reason replaces probability]}]
   (str "^{:by " (pr-str by) " :at " (pr-str at)
        (when reason (str " :reason " (pr-str reason)))
        (when replaces (str " :replaces " (pr-str replaces)))
        (when (some? probability) (str " :probability " (pr-str probability)))
        "} " form-str)))

(defn read-declarations
  "Evaluates the declaration file whose text is `text` (named `file` in
   positions) and returns `{:context :relations :propositions}`; raises a
   `:declare/*` error carrying `:file` and `:line` otherwise. A file that
   requires other contexts needs `read-project`. `host` defaults to the
   standard host (it only supplies the hasher of the `:id`s)."
  ([text file] (read-declarations host-default/host text file))
  ([host text file] (dissoc (first (read-project host [{:file file :text text}])) :file)))
