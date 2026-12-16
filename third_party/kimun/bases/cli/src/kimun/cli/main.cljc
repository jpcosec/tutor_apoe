(ns kimun.cli.main
  "Entry point of the `kimun` CLI (docs/v2/06 §1): parses the command
   line, routes the first token to a command group, renders one envelope on
   stdout and exits with its code. `run` is the pure-of-process core used by
   tests; `-main` adds printing and `System/exit`."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [kimun.cli.args :as args]
            [kimun.cli.client :as client]
            [kimun.cli.errors :as errors]
            [kimun.out.interface.out :as out]
            [kimun.cli.specs :as specs]))

(declare run version-data)

(defn- lazy-call
  "Resolves `sym` lazily on demand and invokes it with `args`."
  [sym & call-args]
  (apply (requiring-resolve sym) call-args))

(def groups
  "First token → group dispatch `(fn [subcommand args opts ctx] envelope)`,
   where `args` are the positional tokens after the subcommand. Command
   namespaces are loaded lazily so `--help` and single commands avoid loading
   unrelated groups."
  {"eval"     (fn [sub args opts ctx]
                (lazy-call 'kimun.ops.interface.plugins/eval-command (if (some? sub) (vec (cons sub args)) (vec args)) opts ctx))
   "repl"     (fn [sub args opts ctx] (lazy-call 'kimun.cli.repl/dispatch sub args opts ctx))
   "plugins"  (fn [sub args opts ctx] (lazy-call 'kimun.ops.interface.plugins/plugins-dispatch sub args opts ctx))
   "types"    (fn [sub args opts ctx] (lazy-call 'kimun.ops.interface.plugins/types-dispatch sub args opts ctx))
   "view"     (fn [sub args opts ctx] (lazy-call 'kimun.ops.interface.plugins/view-dispatch sub args opts ctx))
   "stores"   (fn [sub args opts ctx] (lazy-call 'kimun.cli.commands.stores/dispatch sub args opts ctx))
   "declare"  (fn [sub args opts ctx] (lazy-call 'kimun.cli.commands.declare/dispatch sub args opts ctx))
   "fields"   (fn [sub args opts ctx] (lazy-call 'kimun.cli.commands.fields/dispatch sub args opts ctx))
   "history"  (fn [sub args opts ctx] (lazy-call 'kimun.cli.commands.history/dispatch sub args opts ctx))
   "edit"     (fn [sub args opts ctx] (lazy-call 'kimun.cli.commands.edit/dispatch sub args opts ctx))
   "sparql"   (fn [sub args opts ctx] (lazy-call 'kimun.cli.commands.sparql/dispatch sub args opts ctx))
   "graph"    (fn [sub args opts ctx] (lazy-call 'kimun.cli.commands.graph/dispatch sub args opts ctx))
   "search"   (fn [sub args opts ctx] (lazy-call 'kimun.cli.commands.search/dispatch sub args opts ctx))
   "grep"     (fn [sub args opts ctx] (lazy-call 'kimun.cli.commands.grep/dispatch sub args opts ctx))
   "models"   (fn [sub args opts ctx] (lazy-call 'kimun.cli.commands.models/dispatch sub args opts ctx))
   "vocab"    (fn [sub args opts ctx] (lazy-call 'kimun.cli.commands.vocab/dispatch sub args opts ctx))
   ;; `run` is injected: the HTTP surface cannot require this namespace
   "serve"    (fn [sub args opts ctx] (lazy-call 'kimun.http.serve/dispatch sub args opts (assoc ctx :run run)))
   "resident" (fn [sub args opts ctx] (lazy-call 'kimun.cli.resident/dispatch sub args opts ctx))
   "code"     (fn [sub args opts ctx] (lazy-call 'kimun.cli.commands.code/dispatch sub args opts ctx))
   ;; `run` and the version are injected: the command cannot require this namespace
   "mcp"      (fn [sub args opts ctx] (lazy-call 'kimun.mcp.command/dispatch run (:version (version-data)) sub args opts ctx))
   "pkg"      (fn [sub args opts ctx] (lazy-call 'kimun.cli.commands.pkg/dispatch sub args opts ctx))
   "pod"      (fn [sub args opts ctx] (lazy-call 'kimun.cli.commands.pod/dispatch sub args opts ctx))
   "pdf"      (fn [sub args opts ctx] (lazy-call 'kimun.cli.commands.pdf/dispatch sub args opts ctx))
   "include"  (fn [sub args opts ctx] (lazy-call 'kimun.cli.commands.include/dispatch sub args opts ctx))
   "doctor"   (fn [sub args opts ctx] (lazy-call 'kimun.cli.commands.doctor/dispatch sub args opts ctx))
   "extract"  (fn [sub args opts ctx] (((requiring-resolve 'kimun.cli.commands.direct/dispatcher) "extract") sub args opts ctx))
   "render"   (fn [sub args opts ctx] (((requiring-resolve 'kimun.cli.commands.direct/dispatcher) "render") sub args opts ctx))
   "validate" (fn [sub args opts ctx] (((requiring-resolve 'kimun.cli.commands.direct/dispatcher) "validate") sub args opts ctx))})

(def group-specs
  "The option spec of every group, defined in `kimun.face.cli.specs` so option
   parsing never requires loading all command namespaces."
  specs/group-specs)

(def usage
  "Usage text shown by `kimun`, `kimun help` and `--help`."
  (str/join "\n"
            ["kimun — content-addressed knowledge store (SLDB v2)"
             ""
             "usage: kimun <group> <command> [options]"
             "       kimun '<s-expr>' | eval '<s-expr>' | repl"
             "       kimun --version | --help"
             "       options anywhere: --format json|edn|text [--debug] · -o/--output FILE (write the result instead of printing) · -f/--file FILE (read the input/query from a file)"
             ""
             "kernel & plugins:"
             "  '(...)' | eval [EXPR | -f FILE | --stdin] [--datalevin|--memory|--engine ENGINE] [--read-only] [--no-reading] [--tolerant]  evaluate Clojure / Datalog / SDK S-expressions over kernel DB"
             "  repl [--datalevin|--memory|--engine ENGINE]   stateful interactive Clojure S-expression REPL on stdin/stdout"
             "  plugins [list | show NAME]    list or inspect active baseline and project-governed plugins (`kimun/plugins/*.clj`)"
             "  types list | check [FILE…] | compact [PATH…] [--cluster] [--min-run N]  universal typing & AST compaction"
             "  pkg check [--ring N] | list [--ring N] | new --ring <1|2|3|4> <id> [--dir DIR] [--prefix P] [--iri I] [--quarantine --retire-when C] [--overwrite]   validate pkg.edn manifests, list in ring order, or scaffold per-ring package"
             "             init --kind clj|ui [--dir DIR] [--no-lean] [--lean] · pkg init --overwrite --quarantine --retire-when CRITERIA   refuse to overwrite, run the Lean proofs, mark generated, or set the retirement condition"
             "  pkg init <name> [--kind clj|ui] [--dir DIR] [--no-lean]   generate a complete governed plugin repository (packages/, kimun.lock.edn, formal/lean, CI, hook, AGENTS.md)"
             "  doctor [--strict] [--only expected|repairable|error]   unified project diagnostics classifying findings into expected, repairable, or error"
             "  doctor --compact   rebuild the derived store in place (v3 layout) and drop the legacy DBIs"
             "  vocab compile SOURCE --prefix P [--iri I] [--out F] | check [PREFIX]   compile a Turtle / RDF-XML vocabulary to a deterministic vocab.<P> context, or check sources and round trip"
             "             --author NAME --url URL --rdf-format turtle|xml   who the compiled vocabulary is attributed to, its source URL and its input format"
             "  sparql QUERY | -f|--file FILE [--context C] [--limit N]   read-only SPARQL query (SELECT/ASK/CONSTRUCT/DESCRIBE) over TriG projection"
             "  view export --view NAME|EDN --notation ID [--out FILE]   specIR spec YAML of a view (statechart, uml-class, component, activity); FILE stays under the project root"
             "  graph data [--relation R] [--kind K] [--limit N] | cycles [--relation R] [--limit N]   the propositions as a node/link graph (the same `/api/graph` serves) or the relation cycles"
             "  graph node ID | edges-from NODE | edges-to NODE | neighbors NODE [--relation R] | descendants NODE --relation R   one node with what leaves and reaches it, the propositions of a node, its neighbors, or the transitive closure of a relation"
             "  graph parent NODE --relation R | roots --relation R   the nodes that reach NODE in one step over R, or the tops of R (nodes that reach another one and that nobody reaches)"
             "  graph find TEXT [--kind K] [--limit N]   the nodes whose ID or label holds TEXT, case insensitive, best match first"
             "  search QUERY… [--k N] [--class C]   ranked lexical search (BM25) over the graph's terms: [{:id :title :score :tags}]; --class keeps terms that are, descend from, or are instances of C"
             "  search --eval FILE [--k N] [--class C]   evaluate the search against a YAML question set: {n hit-at-1 hit-at-k mrr tag-hit-at-k}"
             "  graph path FROM TO [--relation R] [--directed] | order [--relation R] | components [--relation R] | similar ID [--relation R] [--limit N]   shortest path, dependency layers, components/isolated, or nodes sharing targets"
             "  graph export [-o FILE] [--relation R]   the whole graph as the portable node-link map (nodes/links: what a graph UI consumes), or write it under the project root"
             "  models list [--counts] | show NAME | check [NAME]   the (def-projection …) models the project declares (--counts adds how many documents each links and reads), the rules of one, or whether the documents they link round-trip"
             "  models add-field NAME TERM --key K --placement frontmatter|title|section [--title T]   make a projection read a field its shape already declares"
             "  models remove-field NAME TERM   stop a projection from reading a field (its shape keeps the property), rolled back if no one would read a required one"
             ""
             "groups:"
             "  stores health [--full]      verdict: ok | degraded (run: …) | needs-human (inspect: …); opens only what git says changed since the pointer"
             "  stores sense [--once] [--full]   one read-only observation: structured signals; opens only what git says changed since the pointer (--full: every document)"
             "  stores changed [--since COMMIT]   what git says changed since COMMIT (default: the pointer) and the state of the marks in those files; read-only"
             "  stores seen [--set COMMIT]   the pointer \"looked up to this commit\" (seen.edn): read it, or move it (COMMIT; HEAD is one); writes only seen.edn"
             "  stores heartbeat [--interval SECONDS] [--beats N] [--full]   repeat that observation; NDJSON stream on stdout, writes nothing"
             "  stores ingest --from-v1 PATH   read an SLDB v1 store (.sldb) into kimun document records, every dropped document or field in :lost with its reason; writes nothing under PATH"
             "  include check [--staged] · gitignore [--write] · hook --install|--uninstall"
             "                              what this repo versions in git, from kimun.include.edn"
             "  extract [MODEL] --input DOC.md [-o|--output FILE]   typed payload of a document (no store needed)"
             "  render [MODEL] --data PAYLOAD.json|yaml [-o|--output FILE]   Markdown of a payload"
             "  validate [MODEL] --input DOC.md | --data FILE [--mode render-validity|strict-roundtrip]"
             "                              MODEL (or --model): X.edn | def-projection NAME in kimun/"
             "  fields get DOC PATH · fields set|create|update DOC PATH VALUE"
             "                              read or write one field of a linked projection document"
             "  history list [--group G] [--actor A] [--path P] [--since ISO] · history show ID"
             "                              the provenance activities every write records (refs/kimun/activities)"
             "  history revert ID | --group G [--actor A] [--reason R]"
             "                              revert activities LIFO; a conflict writes nothing"
             "  edit FILE --edits EDN|-f FILE --expected-hash H [--actor A] [--reason R] [--group G]"
             "                              apply [{:old s :new s}] replacements to FILE atomically (hash-checked; an activity, revertable)"
             "  declare read [FILE…] [--declared-only]   evaluate declaration files (Clojure; none: the *.clj under kimun/) as one project and show their propositions, and the ones their (reading …) readers read from the project files; --declared-only runs no reader"
             "  declare add --to FILE 'FORM' [--context NAME]   append one form to a declaration file if the set still evaluates and the form is new (--context creates the file); one of the two writes of the group"
             "             [--by NAME] [--entry NAME]   the author the form is signed with (default $KIMUN_AUTHOR, else git user.name, else kimun-<entry>)"
             "  declare remove --to FILE 'FORM'                  take that same top-level form out of the file if the project still evaluates without it; git keeps the history"
             "  declare anchors [FILE…] [--since COMMIT]   resolve the (at …) anchors of declarations against the files; with a commit (or the pointer of a store here) git says what changed; read-only"
             "  declare terms [FILE…]       every term of the declarations with how many propositions name it and its dotted ancestors (implicit ones marked); read-only"
             "  declare about TERM [FILE…] [--exact] · about --path PATH [FILE…]   the propositions where TERM (or a more specific one) appears; or what is known of a project file (anchors on it, (files …) patterns that reach it); read-only"
             "             · about --proposition ID   one proposition by canonical ID and the ones that reference it"
             "  declare members 'PATTERN'   the project files (from the project root) (git's, else the directory's) a (files PATTERN) node reaches, expanded now; read-only"
             "  declare generate [--check]  run the recipes of (generated PATH RECIPE) and write each generated document (atomic; never under kimun/, .git/ or .kimun/; if a recipe fails, none); --check writes nothing and exits 3 if any differs"
             "  declare preview [PATH…]     preview the text of (generated PATH RECIPE) in memory without writing; optional PATH filters to those declared recipes"
             "  grep PATTERN [--glob G]... [--literal] [--ignore-case] [--context N] [--limit N]   search project file contents (regex unless --literal; git-ignored and binary files skipped; read-only)"
             "  code catalog                list the read-only Clojure SDK (`sdk/*`) for Code Mode"
             "  code eval CODE              evaluate a read-only Clojure expression in an isolated SCI subprocess (`sdk/*`, 5000 ms timeout, 64 KiB cap; pass `--` before expressions starting with `-`)"
             "  serve [--port N] [--host H] [--token T] [--cors]   HTTP API over the commands (default 127.0.0.1:8787; a non-loopback --host or --cors needs a token; routes are confined to the project)"
             "                              --token (or $KIMUN_SERVE_TOKEN) requires `Authorization: Bearer TOKEN`"
             "  mcp [--extension CMD]…      MCP server over stdio (JSON-RPC, one message per line): declare, stores, code, eval, plugins, types, models, graph and sexpr commands as tools; each --extension CMD is an MCP server over stdio whose tools are mounted too (docs/v2/06, section mcp)"
             "  pod install [--version V]   install the tree-sitter pod of release V (default: this kimun's) into ~/.kimun/pods/<version>/<platform>/, verified against SHA256SUMS and MANIFEST.edn; a project that vendors kimun runs this (or sets KIMUN_POD); --version is rewritten to --pod-version inside this group"
             "  pod path                    which pod the lookup resolves ($KIMUN_POD → user cache → checkout dev build → bundle lib/) and why"
             "  pdf blocks FILE             extract a PDF's text blocks (page, bbox, kind, text); writes nothing"
             "  pdf ingest FILE [--dir DIR] write <name>.pdf.md (derived projection of FILE) next to FILE or under DIR, through the activity funnel; the PDF stays the authority"
             "  resident [status|stop|start]  inspect, stop, or start the per-project resident session server"
             "             --root PATH --socket FILE --lock FILE --idle-ms MS   where the project root and the resident socket, lock and idle timeout are"
             ""
             "options:"
             "  --store PATH    store directory (.kimun or its project dir); else $KIMUN_STORE, else walk-up"
             "  --format FMT    json (default) | edn | text | md | yaml | ast"
             "  --actor NAME    actor recorded in transactions (default human/$USER)"
             "  --debug         print the stacktrace of an unexpected error to stderr"
             "  --wait          if another process is writing the store, wait for it (default: fail with store/busy)"
             ""
             "exit codes: 0 ok · 1 missing · 2 ambiguous · 3 rejected · 4 conflict · 5 store · 6 usage · 7 capability · 70 unexpected"]))

(defn- resource-text [name]
  (some-> (io/resource name) slurp str/trim))

(defn version-data
  "`{:version :kernel :bb :git}` from resources/VERSION, the running Babashka
   and resources/git-sha (\"dev\" when absent)."
  []
  {:version (or (resource-text "VERSION") "unknown")
   :kernel "sldb-v2"
   :bb (or (System/getProperty "babashka.version") "n/a")
   :git (or (resource-text "git-sha") "dev")})

(defn- format-of
  "The `--format` value present in raw `argv`, for rendering parse errors."
  [argv]
  (let [v (second (drop-while #(not= "--format" %) argv))]
    (if (contains? args/formats v) v "json")))

(defn- route [{:keys [args opts]} ctx argv]
  (let [[group sub] args]
    (cond
      (or (empty? argv) (:help opts) (= "help" group))
      (out/ok "help" {:data {:usage usage}})

      (or (:version opts) (= "version" group))
      (out/ok "version" {:data (version-data)})

      (contains? groups group)
      ((groups group) sub (vec (drop 2 args)) opts ctx)

      (and (string? group) (str/starts-with? (str/triml group) "("))
      (lazy-call 'kimun.ops.interface.plugins/eval-command (vec args) opts ctx)

      :else
      (or (lazy-call 'kimun.ops.interface.plugins/dispatch-governed group sub (vec (drop 2 args)) opts ctx)
          (out/failure :eval/not-available
                       (str "the evaluator surface (kimun " (str/join " " args) ") is not a known group or governed plugin; known groups: " (str/join ", " (sort (keys groups))))
                       {:tokens (vec args)}
                       6)))))

(defn- rewrite-pod-version
  "`--version` means this CLI's version everywhere except inside the `pod`
   group, where `pod install --version V` names the release to install from
   (docs/v2/06 pod group): rewrite it to `--pod-version` before parsing so
   the global boolean `--version` does not swallow it. Tokens after `--`
   are positional and pass through untouched."
  [argv]
  (if (not= "pod" (first argv))
    argv
    (loop [xs (seq argv) out [] sep? false]
      (if-not xs
        out
        (let [t (first xs)]
          (cond
            sep? (recur (next xs) (conj out t) true)
            (= "--" t) (recur (next xs) (conj out t) true)
            (= "--version" t) (recur (next xs) (conj out "--pod-version") false)
            (str/starts-with? t "--version=") (recur (next xs) (conj out (str "--pod-version=" (subs t 10))) false)
            :else (recur (next xs) (conj out t) false)))))))

(defn run
  "Runs `argv` with environment map `env` and working directory `cwd`; returns
   `{:envelope e :fmt fmt}` without printing or exiting. Every error becomes a
   failure envelope through `kimun.face.cli.errors/wrap`."
  [argv env cwd]
  (let [argv (rewrite-pod-version (vec argv))
        parsed (errors/wrap #(args/parse argv env group-specs))]
    (if (false? (:ok parsed))
      {:envelope parsed :fmt (format-of argv)}
      (let [ctx {:env env :cwd cwd}
            envelope (errors/wrap #(route parsed ctx argv))
            help? (= "help" (:command envelope))]
        {:envelope envelope
         :fmt (if help? "text" (get-in parsed [:opts :format]))
         :debug (boolean (get-in parsed [:opts :debug]))}))))

(defn -main
  "Prints the envelope of `run` to stdout and exits with its code; forwards
   eligible commands to the per-project resident unless `KIMUN_NO_RESIDENT=1`.
   When the resident fails, stderr says so before running locally. With `--debug`
   the stacktrace of a failure goes to stderr. An envelope whose
   metadata says `:streamed` already wrote its output and is not printed."
  [& argv]
  (let [env (System/getenv)
        cwd (System/getProperty "user.dir")
        fwd (client/try-forward argv env cwd (keys groups))]
    (if (:forwarded fwd)
      (do
        (when (and (not (:streamed fwd)) (some? (:output fwd)))
          (println (:output fwd))
          (flush))
        (when-let [err (:err fwd)]
          (binding [*out* *err*]
            (print err)
            (flush)))
        (System/exit (:exit fwd)))
      (let [_ (when-let [why (:failure fwd)]
                (binding [*out* *err*]
                  (println (str "kimun: the resident could not answer (" why "); running locally"))
                  (flush)))
            {:keys [envelope fmt debug]} (run argv env cwd)]
        (when-not (:streamed (meta envelope))
          (println (out/emit envelope fmt)))
        (when-let [t (and debug (:throwable (meta envelope)))]
          (binding [*out* *err*] (.printStackTrace ^Throwable t (java.io.PrintWriter. *out* true))))
        (flush)
        (System/exit (out/exit-code envelope))))))
