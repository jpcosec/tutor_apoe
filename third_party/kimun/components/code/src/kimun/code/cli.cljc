(ns kimun.code.cli
  "The commands of a Python command-line program read STATICALLY from its
   tree-sitter CST (SLDB_1/sala/2026-12-02-migracion-kimun/como-funciona.md §4
   point 2; the facts of sldb's `CliCommandDoc`: command path, synopsis,
   arguments). Nothing is imported or run.

   What it recognizes, inside one file:
   - argparse: `v = argparse.ArgumentParser(…)`, `s = v.add_subparsers(…)`,
     `p = s.add_parser(\"name\", help=…)`, `p.add_argument(…)` (also on a
     group of `p` made with `add_argument_group` or
     `add_mutually_exclusive_group`) and `p.set_defaults(func=h)`; a variable
     is followed through plain assignments in source order, inside the function
   that assigns it (or at module level). A subparsers object
     the file does not create (a function parameter: `def register(sub): …`)
     gives its commands with `:resolved false`: their path starts at that
     object, not at the program.
   - click and Typer: `@click.group()` (the root), `@click.command()`,
     `@g.group(…)` and `@g.command(…)` on a group `g` of the file, `v =
     typer.Typer()`, `v.add_typer(w, name=…)`, `@click.option(…)` and
     `@click.argument(…)`. The name of a command is its `name` (first string
     argument or `name=`), else the function name with `_` as `-`; its help is
     `help=`, else the first line of the docstring.

   Out of scope (needs running the program): parsers built in loops or from
   data, commands registered by plugins or reflection, Typer options declared
   as function parameters.

   Pure over the CST but for the pod call (`kimun.code.anchors/parse`)."
  (:require [clojure.string :as str]
            [kimun.code.anchors :as anchors]
            [kimun.code.grammars :as grammars]))

(defn- nodes
  "Every node of the tree under `root`, in source (pre-)order."
  [root]
  (tree-seq #(seq (:children %)) :children root))

(defn- value
  "The Python literal `node` as data: strings, numbers, booleans, nil, vectors;
   any other expression as its source text."
  [bytes node]
  (case (:type node)
    ("string" "concatenated_string") (anchors/string-value bytes node)
    "integer" (or (parse-long (str/replace (anchors/node-text bytes node) "_" "")) (anchors/node-text bytes node))
    "float" (or (parse-double (anchors/node-text bytes node)) (anchors/node-text bytes node))
    "true" true
    "false" false
    "none" nil
    ("list" "tuple" "set") (mapv #(value bytes %) (anchors/named-children node))
    (anchors/node-text bytes node)))

(defn- call-parts
  "`{:receiver r :method m :callee c :args [v …] :kwargs {k v}}` of the `call`
   node: `r` is the source text of the object of an attribute call, `m` its
   attribute, `c` the whole callee text."
  [bytes call]
  (let [f (anchors/field-child call "function")
        argl (anchors/field-child call "arguments")
        kids (when argl (anchors/named-children argl))]
    {:receiver (when (= "attribute" (:type f)) (anchors/node-text bytes (anchors/field-child f "object")))
     :method (if (= "attribute" (:type f))
               (anchors/node-text bytes (anchors/field-child f "attribute"))
               (anchors/node-text bytes f))
     :callee (anchors/node-text bytes f)
     :args (mapv #(value bytes %) (remove #(= "keyword_argument" (:type %)) kids))
     :kwargs (into {} (for [k kids :when (= "keyword_argument" (:type k))]
                        [(anchors/node-text bytes (anchors/field-child k "name"))
                         (value bytes (anchors/field-child k "value"))]))}))

(def ^:private argument-keys
  ["help" "required" "default" "choices" "action" "nargs" "type" "dest" "metavar"])

(defn- argument
  "The argument fact of an `add_argument`/`option`/`argument` call."
  [{:keys [args kwargs]}]
  (merge {:names (filterv string? args)}
         (into {} (for [k argument-keys :when (contains? kwargs k)] [(keyword k) (get kwargs k)]))))

(defn- assigned-calls
  "start byte of a call → the variable a plain assignment binds it to."
  [bytes root]
  (into {} (for [n (nodes root)
                 :when (= "assignment" (:type n))
                 :let [l (anchors/field-child n "left") r (anchors/field-child n "right")]
                 :when (and (= "identifier" (:type l)) (= "call" (:type r)))]
             [(:start_byte r) (anchors/node-text bytes l)])))

(defn- scoped-calls
  "`[[call scope] …]` of every `call` under `node`, in source order; `scope` is
   the start byte of the nearest enclosing function definition, or `:module`."
  [node scope]
  (let [scope' (if (= "function_definition" (:type node)) (:start_byte node) scope)]
    (concat (when (= "call" (:type node)) [[node scope]])
            (mapcat #(scoped-calls % scope') (:children node)))))

(defn- argparse-commands
  "The argparse commands of the file (see the namespace docstring)."
  [bytes root]
  (let [bound (assigned-calls bytes root)
        step
        (fn [{:keys [env] :as st} [call scope]]
          (let [{:keys [receiver method kwargs args] :as c} (call-parts bytes call)
                var (get bound (:start_byte call))
                obj (or (get env [scope receiver]) (get env [:module receiver]))
                bind (fn [st o] (if var (assoc-in st [:env [scope var]] o) st))]
            (cond
              (str/ends-with? (:callee c) "ArgumentParser")
              (let [k [[] (:start_byte call)]]
                (-> st
                    (bind {:kind :parser :path [] :resolved true :key k})
                    (assoc-in [:cmds k] {:path [] :root true :resolved true :framework :argparse
                                         :prog (get kwargs "prog") :help (get kwargs "description")
                                         :lines (anchors/span-lines call) :arguments []})))

              (= "add_subparsers" method)
              (bind st (if (= :parser (:kind obj))
                         {:kind :subparsers :path (:path obj) :resolved (:resolved obj)}
                         {:kind :subparsers :path [] :resolved false :receiver receiver}))

              (and (= "add_parser" method) (string? (first args)))
              (let [sp (if (= :subparsers (:kind obj)) obj {:path [] :resolved false :receiver receiver})
                    path (conj (:path sp) (first args))
                    k [path (:start_byte call)]]
                (-> st
                    (bind {:kind :parser :path path :resolved (:resolved sp) :key k})
                    (assoc-in [:cmds k] (cond-> {:path path :resolved (:resolved sp) :framework :argparse
                                                 :help (get kwargs "help") :lines (anchors/span-lines call)
                                                 :arguments []}
                                          (not (:resolved sp)) (assoc :receiver (or (:receiver sp) receiver))
                                          (contains? kwargs "aliases") (assoc :aliases (get kwargs "aliases"))))))

              (and (#{"add_argument_group" "add_mutually_exclusive_group"} method) (= :parser (:kind obj)))
              (bind st obj)

              (and (= "add_argument" method) (= :parser (:kind obj)))
              (update-in st [:cmds (:key obj) :arguments] conj (argument c))

              (and (= "set_defaults" method) (= :parser (:kind obj)) (contains? kwargs "func"))
              (assoc-in st [:cmds (:key obj) :handler] (str (get kwargs "func")))

              :else st)))
        calls (scoped-calls root :module)]
    (->> (reduce step {:env {} :cmds (sorted-map-by (fn [a b] (compare (second a) (second b))))} calls)
         :cmds vals vec)))

(defn- dashed [s] (str/replace s "_" "-"))

(defn- decorated-functions
  "`[{:fn name :decorators [call-parts …] :node n :doc s}]` of every decorated
   function of the file."
  [bytes root]
  (for [n (nodes root)
        :when (= "decorated_definition" (:type n))
        :let [d (anchors/field-child n "definition")]
        :when (= "function_definition" (:type d))]
    {:fn (anchors/node-text bytes (anchors/field-child d "name"))
     :node n
     :decorators (vec (for [dec (anchors/named-children n)
                            :when (= "decorator" (:type dec))
                            :let [e (first (anchors/named-children dec))]
                            :when (= "call" (:type e))]
                        (call-parts bytes e)))
     :doc (let [body (anchors/field-child d "body")
                s (first (remove #(= "comment" (:type %)) (anchors/named-children body)))
                lit (when (= "expression_statement" (:type s)) (first (anchors/named-children s)))]
            (when (#{"string" "concatenated_string"} (:type lit))
              (anchors/cleandoc (anchors/string-value bytes lit))))}))

(defn- click-name
  "The name a `command`/`group` decorator call gives, or the dashed `fn-name`."
  [{:keys [args kwargs]} fn-name]
  (or (get kwargs "name") (first (filter string? args)) (dashed fn-name)))

(defn- click-commands
  "The click and Typer commands of the file (see the namespace docstring)."
  [bytes root]
  (let [fns (decorated-functions bytes root)
        root-group? (fn [c] (contains? #{"click.group" "group" "typer.Typer" "click.Group"} (:callee c)))
        ;; group name → {:parent p :name n} (parent nil = the program)
        typers (for [n (nodes root)
                     :when (= "assignment" (:type n))
                     :let [r (anchors/field-child n "right")]
                     :when (and (= "call" (:type r)) (root-group? (call-parts bytes r)))]
                 [(anchors/node-text bytes (anchors/field-child n "left")) {:parent nil}])
        added (for [n (nodes root)
                    :when (= "call" (:type n))
                    :let [c (call-parts bytes n)]
                    :when (and (= "add_typer" (:method c)) (string? (get (:kwargs c) "name"))
                               (string? (first (:args c))))]
                [(first (:args c)) {:parent (:receiver c) :name (get (:kwargs c) "name")}])
        dec-groups (for [{:keys [fn decorators]} fns
                         c decorators
                         :when (or (root-group? c) (= "group" (:method c)))]
                     [fn (if (root-group? c) {:parent nil} {:parent (:receiver c) :name (click-name c fn)})])
        groups (into {} (concat typers added dec-groups))
        typer? (some #(= "typer.Typer" (:callee (call-parts bytes %)))
                     (filter #(= "call" (:type %)) (nodes root)))
        path-of (fn path-of [g seen]
                  (let [{:keys [parent name]} (get groups g)]
                    (cond
                      (contains? seen g) nil
                      (nil? parent) (if name [name] [])
                      (contains? groups parent) (some-> (path-of parent (conj seen g)) (conj name))
                      :else nil)))
        options (fn [decs] (vec (for [c decs :when (#{"option" "argument" "click.option" "click.argument"} (:callee c))]
                                  (cond-> (argument c) (str/ends-with? (:callee c) "argument") (assoc :positional true)))))]
    (vec (for [{:keys [fn decorators doc node]} fns
               c decorators
               :let [cmd? (= "command" (:method c))
                     grp? (and (not (root-group? c)) (= "group" (:method c)))
                     standalone? (contains? #{"click.command" "command"} (:callee c))]
               :when (or cmd? grp? standalone? (root-group? c))
               :let [parent (when-not standalone? (:receiver c))
                     base (cond
                            standalone? []
                            (root-group? c) nil
                            (contains? groups parent) (path-of parent #{})
                            :else nil)
                     path (cond
                            (root-group? c) []
                            base (conj base (click-name c fn))
                            :else [(click-name c fn)])]]
           (cond-> {:path path
                    :root (root-group? c)
                    :resolved (or (root-group? c) standalone? (some? base))
                    :framework (if typer? :typer :click)
                    :help (or (get (:kwargs c) "help") (some-> doc str/split-lines first str/trim))
                    :docstring doc
                    :handler fn
                    :group grp?
                    :lines (anchors/span-lines node)
                    :arguments (options decorators)}
             (and (not (root-group? c)) (not standalone?) (nil? base)) (assoc :receiver parent))))))

(defn commands
  "The commands of the Python `text` (see the namespace docstring), in source
   order: `[{:path [s …] :framework :argparse|:click|:typer :root bool
   :resolved bool :help :lines :arguments [{:names :help :required :default
   :choices :action …}] …}]`; a `:root` entry is the program itself (path
   `[]`). `cst` defaults to parsing `text` as Python."
  ([text] (commands text (anchors/parse grammars/python text)))
  ([text cst]
   (let [root (if (vector? cst) (first cst) cst)
         bytes #?(:clj (.getBytes ^String text java.nio.charset.StandardCharsets/UTF_8)
                  :cljs (.encode (js/TextEncoder.) text))]
     (->> (concat (argparse-commands bytes root) (click-commands bytes root))
          (sort-by (comp first :lines))
          vec))))
