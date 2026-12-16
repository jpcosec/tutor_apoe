(ns kimun.mcp.mcp
  "The MCP surface of kimun (docs/v2/06, section `mcp`): a Model Context Protocol
   server over stdio, as pure data and functions. Like the HTTP surface it is a
   table over the commands and re-implements none: a *tool* is data
   `{:name :description :inputSchema :argv (fn [arguments] argv) :read-only bool}`;
   `tools/call` validates the arguments against the schema, turns them into the
   argv of the CLI and calls the injected `run` (`(fn [argv env cwd] {:envelope e})`,
   injected by the caller, never required here).

   Messages are JSON-RPC 2.0, one per line. `handle-line` maps a line to the line
   to answer, or nil when nothing is answered (a notification never is)."
  (:require [cheshire.core :as json]
            [clojure.string :as str]
            [kimun.ops.interface.envelope :as envelope]))

(def supported-versions
  "Protocol versions the server answers to as asked; others get `default-version`."
  #{"2024-11-05" "2025-03-26" "2025-06-18"})

(def default-version
  "Protocol version answered when the client asks for one not in `supported-versions`."
  "2024-11-05")

;; ------------------------------------------------------------------ the table

(def ^:private files-prop
  {:type "array" :items {:type "string"}
   :description "Declaration files (relative to the working directory); none: the *.clj under kimun/"})

(defn- obj
  "A JSON Schema object with `props`, `required` names and no extra properties."
  [props & [required]]
  (cond-> {:type "object" :properties props :additionalProperties false}
    (seq required) (assoc :required (vec required))))

(defn- files-of [a] (vec (get a "files")))

(def tools
  "The tools, as data. Only `kimun_declare_add`, `kimun_declare_remove`, `kimun_declare_generate`, `kimun_history_revert` and `kimun_edit_file` write."
  [{:name "kimun_declare_read" :read-only true
    :description "Evaluate declaration files as one project and list the propositions they produce, plus the ones their (reading ...) readers read from the project files (each with its source); declared_only runs no reader."
    :inputSchema (obj {:files files-prop
                       :declared_only {:type "boolean" :description "Do not run the readers: only what the declarations say"}})
    :argv (fn [a] (cond-> (into ["declare" "read"] (files-of a))
                    (true? (get a "declared_only")) (conj "--declared-only")))}
   {:name "kimun_declare_anchors" :read-only true
    :description "Resolve the (at ...) anchors of the declarations against the files; with `since` (a commit) git says what changed."
    :inputSchema (obj {:files files-prop :since {:type "string" :description "Commit to compare from"}})
    :argv (fn [a] (cond-> (into ["declare" "anchors"] (files-of a))
                    (get a "since") (into ["--since" (get a "since")])))}
   {:name "kimun_declare_terms" :read-only true
    :description "Every term of the declarations with how many propositions name it and its dotted ancestors."
    :inputSchema (obj {:files files-prop})
    :argv (fn [a] (into ["declare" "terms"] (files-of a)))}
   {:name "kimun_declare_about" :read-only true
    :description "The propositions where `term` (or a more specific one) appears; or with `path`, what is known of a project file; or with `proposition`, that proposition ID and propositions referencing it. Give exactly one of term, path or proposition."
    :inputSchema (obj {:term {:type "string" :description "A term, e.g. UI.view"}
                       :path {:type "string" :description "A project file, relative to the working directory"}
                       :proposition {:type "string" :description "Canonical SHA-256 proposition ID"}
                       :exact {:type "boolean" :description "With term: only the term itself, not the more specific ones"}
                       :files files-prop})
    :check (fn [a]
             (cond
               (not= 1 (count (filter #(contains? a %) ["term" "path" "proposition"])))
               "give exactly one of `term`, `path` or `proposition`"

               (and (contains? a "exact") (not (contains? a "term")))
               "`exact` only applies with `term`"

               :else nil))
    :argv (fn [a] (cond-> (cond
                            (contains? a "term") (into ["declare" "about" (get a "term")] (files-of a))
                            (contains? a "path") (into ["declare" "about" "--path" (get a "path")] (files-of a))
                            :else (into ["declare" "about" "--proposition" (get a "proposition")] (files-of a)))
                    (true? (get a "exact")) (conj "--exact")))}
   {:name "kimun_declare_members" :read-only true
    :description "The project files a (files PATTERN) node reaches, expanded now."
    :inputSchema (obj {:pattern {:type "string" :description "A file pattern, relative to the project root"}} ["pattern"])
    :argv (fn [a] ["declare" "members" (get a "pattern")])}
   {:name "kimun_changed" :read-only true
    :description "What git says changed since the pointer (or `since`), and the state of the marks on those files."
    :inputSchema (obj {:since {:type "string" :description "Commit to compare from"}})
    :argv (fn [a] (cond-> ["stores" "changed"] (get a "since") (into ["--since" (get a "since")])))}
   {:name "kimun_seen" :read-only true
    :description "The pointer \"looked up to this commit\" of the store."
    :inputSchema (obj {})
    :argv (fn [_] ["stores" "seen"])}
   {:name "kimun_health" :read-only true
    :description "The verdict of the store: ok, degraded or needs-human."
    :inputSchema (obj {})
    :argv (fn [_] ["stores" "health"])}
   {:name "kimun_declare_preview" :read-only true
    :description "Preview the text produced by the recipes of the generated documents ((generated path recipe) in the declarations) without writing anything to disk; optional `paths` filters to specific generated paths."
    :inputSchema (obj {:paths {:type "array" :items {:type "string"}
                               :description "Generated file paths (relative to the working directory); none or empty: all declared recipes"}})
    :argv (fn [a] (into ["declare" "preview"] (get a "paths")))}
   {:name "kimun_code_catalog" :read-only true
    :description "List the read-only Clojure SDK (`sdk/*`) available to `kimun_code_eval`, with signatures, docs, limits, and examples."
    :inputSchema (obj {})
    :argv (fn [_] ["code" "catalog"])}
   {:name "kimun_code_eval" :read-only true :raw true
    :description "Read-only Code Mode: evaluate Clojure code inside an isolated SCI sandbox (`kimun.code` namespace) exposing only the 11 read-only `sdk/*` functions (`sdk/catalog`, `sdk/read`, `sdk/anchors`, `sdk/terms`, `sdk/about`, `sdk/about-path`, `sdk/members`, `sdk/changed`, `sdk/seen`, `sdk/health`, `sdk/grep`). Runs in a hard-timeout subprocess (5000 ms default) with no Java interop, no disk/network/eval, and a 64 KiB JSON output cap."
    :inputSchema (obj {:code {:type "string"
                              :description "Clojure expression(s) to evaluate using `clojure.core` and `sdk/*`."}}
                      ["code"])
    :argv (fn [a] ["code" "eval" "--" (get a "code")])}
   {:name "kimun_declare_generate_check" :read-only true
    :description "Run the recipes of the generated documents ((generated path recipe) in the declarations) and say which files are missing or differ from what their recipe gives today; writes nothing. Fails (exit 3) when any differs."
    :inputSchema (obj {})
    :argv (fn [_] ["declare" "generate" "--check"])}
   {:name "kimun_declare_generate" :read-only false
    :description "WRITES: run the recipes of the generated documents and write each declared file (atomically; never under kimun/, .git/ or .kimun/); says created, updated or unchanged. If any recipe fails nothing is written."
    :inputSchema (obj {})
    :argv (fn [_] ["declare" "generate"])}
   {:name "kimun_declare_add" :read-only false
    :description "WRITES: append one form to a declaration file if the set still evaluates and the form is new, signed ^{:by AUTHOR :at NOW}; `context` creates the file with (ns CONTEXT); `by` names the author."
    :inputSchema (obj {:to {:type "string" :description "Declaration file (relative to the working directory)"}
                       :form {:type "string" :description "One Clojure form, e.g. (isa x Y)"}
                       :context {:type "string" :description "Context name, to create the file when it does not exist"}
                       :by {:type "string" :description "Author the form is signed with; default $KIMUN_AUTHOR, else git user.name, else kimun-mcp"}}
                      ["to" "form"])
    :argv (fn [a] (cond-> ["declare" "add" "--to" (get a "to") (get a "form") "--entry" "mcp"]
                    (get a "context") (into ["--context" (get a "context")])
                    (get a "by") (into ["--by" (get a "by")])))}
   {:name "kimun_declare_remove" :read-only false
    :description "WRITES: remove the top-level form matching FORM from a declaration file if the project still evaluates without it (signature metadata ^:by/^:at ignored); git keeps the history; with no match it answers removed=false."
    :inputSchema (obj {:to {:type "string" :description "Declaration file (relative to the working directory)"}
                       :form {:type "string" :description "The top-level Clojure form to remove, e.g. (isa x Y)"}}
                      ["to" "form"])
    :argv (fn [a] ["declare" "remove" "--to" (get a "to") (get a "form")])}
   {:name "kimun_edit_file" :read-only false :raw true
    :description "WRITES: apply exact replacements to an existing file atomically through the SDK edit-file!: `edits` is an EDN list of {:old s :new s :replace-all? bool} maps matched against one snapshot (unique unless replace-all, non-overlapping, with trimmed/whitespace/indentation/typographic fallbacks reported per edit); `expected_hash` (sha256 of the file as read) is required and a mismatch writes nothing. Recorded as a provenance activity (revertable with kimun_history_revert)."
    :inputSchema (obj {:path {:type "string" :description "Project file to edit, relative to the working directory"}
                       :edits {:type "string" :description "EDN list of {:old s :new s :replace-all? bool} maps, e.g. [{:old \"alpha\" :new \"ALPHA\"}]"}
                       :expected_hash {:type "string" :description "SHA-256 of the file as read (the :content-hash of decompose-doc)"}
                       :actor {:type "string" :description "Actor recorded on the activity"}
                       :reason {:type "string" :description "Reason recorded on the activity"}
                       :group {:type "string" :description "Group recorded on the activity"}}
                      ["path" "edits" "expected_hash"])
    :argv (fn [a] (cond-> ["edit" (get a "path") "--edits" (get a "edits") "--expected-hash" (get a "expected_hash")]
                    (get a "actor") (into ["--actor" (get a "actor")])
                    (get a "reason") (into ["--reason" (get a "reason")])
                    (get a "group") (into ["--group" (get a "group")])))}
   {:name "kimun_history_list" :read-only true
    :description "List the provenance activities every write records (oldest first), filtered by group, actor, path or since (ISO instant)."
    :inputSchema (obj {:group {:type "string" :description "Only activities of this group"}
                       :actor {:type "string" :description "Only activities by this actor"}
                       :path {:type "string" :description "Only activities touching this path"}
                       :since {:type "string" :description "ISO instant; only activities at or after it"}})
    :argv (fn [a] (cond-> ["history" "list"]
                    (get a "group") (into ["--group" (get a "group")])
                    (get a "actor") (into ["--actor" (get a "actor")])
                    (get a "path") (into ["--path" (get a "path")])
                    (get a "since") (into ["--since" (get a "since")])))}
   {:name "kimun_history_show" :read-only true
    :description "One recorded activity by id: actor, op, time, reason/group/reverts and per-file before/after hashes."
    :inputSchema (obj {:id {:type "string" :description "The activity id"}} ["id"])
    :argv (fn [a] ["history" "show" (get a "id")])}
   {:name "kimun_history_revert" :read-only false
    :description "WRITES: revert an activity by id, or a whole group (--group), LIFO; every entry is validated first and a conflict writes nothing (diffs per file). Reverting an already-reverted activity answers already-reverted."
    :inputSchema (obj {:id {:type "string" :description "Activity id to revert (or `group`)"}
                       :group {:type "string" :description "Group to revert LIFO (instead of `id`)"}
                       :actor {:type "string" :description "Actor recorded on the revert activity"}
                       :reason {:type "string" :description "Reason recorded on the revert activity"}})
    :argv (fn [a] (cond-> (if (get a "group") ["history" "revert" "--group" (get a "group")] ["history" "revert" (get a "id")])
                    (get a "actor") (into ["--actor" (get a "actor")])
                    (get a "reason") (into ["--reason" (get a "reason")])))}
   {:name "kimun_eval" :read-only true :raw true
    :description "Evaluate read-only Clojure S-expressions, Datomic Datalog queries, and SDK read primitives (`sdk-catalog`, `graph-data`, `decompose-doc`, `anchors`, `check-types`, `compact-ast`) against the live kernel DB session (`--read-only`)."
    :inputSchema (obj {:code {:type "string" :description "Clojure / Datalog expression to evaluate, e.g. `(q [:find ?e :where [?e :prop/r \"in-ring\"]])`"}}
                      ["code"])
    :argv (fn [a] ["eval" "--read-only" "--" (get a "code")])}
   {:name "kimun_eval_write" :read-only false :raw true
    :description "WRITES: evaluate mutating Clojure S-expressions (`declare-add!`, `save-blocks!`, `write-file!`, `generate!`, `assert!`, `retract!`, `assert-prop`, `def-type`, `type-of`, `d-transact!`) against the live project session. `assert!` persists a proposition as a declaration (survives reload); `assert-prop` is session-only scratch."
    :inputSchema (obj {:code {:type "string" :description "Clojure / SDK S-expression(s) to evaluate with write access."}}
                      ["code"])
    :argv (fn [a] ["eval" "--" (get a "code")])}
   {:name "kimun_sexpr_catalog" :read-only true
    :description "List all built-in Kernel REPL and Ring 3 S-expression SDK forms with signatures, descriptions, and examples."
    :inputSchema (obj {})
    :argv (fn [_] ["eval" "--read-only" "--" "(sdk-catalog)"])}
   {:name "kimun_plugins_list" :read-only true
    :description "List all baseline and project-governed plugins (`kimun/plugins/*.clj`) and their commands."
    :inputSchema (obj {})
    :argv (fn [_] ["plugins" "list"])}
   {:name "kimun_types_list" :read-only true
    :description "List governed `def-type` schemas and `type-of` bindings registered in the project."
    :inputSchema (obj {})
    :argv (fn [_] ["types" "list"])}
   {:name "kimun_types_check" :read-only true
    :description "Validate governed universal types across Markdown docs, sections, spans, Clojure code definitions, and docstrings."
    :inputSchema (obj {})
    :argv (fn [_] ["types" "check"])}
   {:name "kimun_types_compact" :read-only true
    :description "Compact ASTs and infer structural signatures for project files (optional `paths`, else whole project)."
    :inputSchema (obj {:paths {:type "array" :items {:type "string"}
                               :description "Optional project file paths to compact; omit for all project files."}})
    :argv (fn [a] (into ["types" "compact"] (get a "paths")))}
   {:name "kimun_models_list" :read-only true
    :description "The `(def-projection …)` models the project declares: each one's name, class, shape and the fields it reads."
    :inputSchema (obj {})
    :argv (fn [_] ["models" "list"])}
   {:name "kimun_models_show" :read-only true
    :description "The rules of one declared model: its class, shape, template, the fields it reads and what a round trip may not keep."
    :inputSchema (obj {:name {:type "string" :description "The projection name, as models list gives it"}} ["name"])
    :argv (fn [a] ["models" "show" (get a "name")])}
   {:name "kimun_models_remove_field" :read-only false
    :description "WRITES: stops the declared model from reading a field, taking its entry out of the projection's :fields map. The shape keeps the property; the write is rolled back, with the reason, when the project stops reading or a shape is left with nothing to read a field it requires."
    :inputSchema (obj {:name {:type "string" :description "The projection name, as models list gives it"}
                       :term {:type "string" :description "The field term, e.g. note.model/tags"}} ["name" "term"])
    :argv (fn [a] ["models" "remove-field" (get a "name") (get a "term")])}
   {:name "kimun_models_add_field" :read-only false
    :description "WRITES: makes the declared model read a field its shape already declares, appending the entry to the projection's :fields map. A field the shape does not declare is refused; the write is rolled back with what the reader said."
    :inputSchema (obj {:name {:type "string" :description "The projection name"}
                       :term {:type "string" :description "The field term, e.g. note.model/summary"}
                       :key {:type "string" :description "The key the field is read from"}
                       :placement {:type "string" :description "frontmatter, title or section"}
                       :title {:type "string" :description "The section title, for a section field"}}
                      ["name" "term" "key" "placement"])
    :argv (fn [a] (cond-> ["models" "add-field" (get a "name") (get a "term")
                           "--key" (get a "key") "--placement" (get a "placement")]
                    (get a "title") (into ["--title" (get a "title")])))}
   {:name "kimun_models_check" :read-only true
    :description "Whether the documents the declared models link can be read and written under them: unreadable documents, broken round trips and shape violations fail."
    :inputSchema (obj {:name {:type "string" :description "Optional: only this model"}})
    :argv (fn [a] (cond-> ["models" "check"]
                    (get a "name") (conj (get a "name"))))}
   {:name "kimun_graph_data" :read-only true
    :description "The propositions of the project as a node/link graph: nodes (id, label, kind, semantics), edges (source, target, relation as its context writes it, at) and stats. Same data as GET /api/graph."
    :inputSchema (obj {:relation {:type "string" :description "Only this relation, e.g. desk/isa"}
                       :kind {:type "string" :description "Only the edges that touch a node of this kind"}
                       :limit {:type "integer" :description "Keep at most this many edges (default 300)"}})
    :argv (fn [a] (cond-> ["graph" "data"]
                    (get a "relation") (into ["--relation" (get a "relation")])
                    (get a "kind") (into ["--kind" (get a "kind")])
                    (get a "limit") (into ["--limit" (str (get a "limit"))])))}
   {:name "kimun_graph_node" :read-only true
    :description "One node of the graph with what leaves it (`out`) and what reaches it (`in`), each edge with its relation, context and declaration site."
    :inputSchema (obj {:node {:type "string" :description "The node ID, e.g. a term or an anchor ID"}} ["node"])
    :argv (fn [a] ["graph" "node" (get a "node")])}
   {:name "kimun_graph_neighbors" :read-only true
    :description "The nodes joined to `node` by any relation (or by `relation`), each with the relation and whether it leaves (`out`) or reaches (`in`) the node."
    :inputSchema (obj {:node {:type "string" :description "The node ID"}
                       :relation {:type "string" :description "Only this relation"}} ["node"])
    :argv (fn [a] (cond-> ["graph" "neighbors" (get a "node")]
                    (get a "relation") (into ["--relation" (get a "relation")])))}
   {:name "kimun_graph_descendants" :read-only true
    :description "The transitive closure of `node` over `relation`, nearest first; a cycle is walked once."
    :inputSchema (obj {:node {:type "string" :description "The node ID"}
                       :relation {:type "string" :description "The relation to walk, e.g. vocab.rdfs/subClassOf"}} ["node" "relation"])
    :argv (fn [a] ["graph" "descendants" (get a "node") "--relation" (get a "relation")])}
   {:name "kimun_graph_export" :read-only true
    :description "The whole graph as the portable node-link map ({\"directed\" \"multigraph\" \"graph\" \"nodes\" \"links\"}), the shape a graph UI consumes; `relation` keeps the links of one relation."
    :inputSchema (obj {:relation {:type "string" :description "Only the links of this relation, as its context writes it"}})
    :argv (fn [a] (cond-> ["graph" "export"]
                    (get a "relation") (into ["--relation" (get a "relation")])))}
   {:name "kimun_graph_parent" :read-only true
    :description "The nodes that reach `node` in one step over `relation` (the reverse of one step of `descendants`), each with its proposition."
    :inputSchema (obj {:node {:type "string" :description "The node ID"}
                       :relation {:type "string" :description "The relation to walk"}} ["node" "relation"])
    :argv (fn [a] ["graph" "parent" (get a "node") "--relation" (get a "relation")])}
   {:name "kimun_graph_roots" :read-only true
    :description "The tops of `relation`: the nodes that reach another node over it and that no other node reaches over it. A node outside the relation is not a root of it, and a cycle with no entrance has no root."
    :inputSchema (obj {:relation {:type "string" :description "The relation whose tops are asked for"}} ["relation"])
    :argv (fn [a] ["graph" "roots" "--relation" (get a "relation")])}
   {:name "kimun_graph_find" :read-only true
    :description "The nodes whose ID or label holds `text`, case insensitive, best match first (exact label, label prefix, exact ID, then the ones that hold it). Text over the graph the declarations name, not over the files."
    :inputSchema (obj {:text {:type "string" :description "The text to look for"}
                       :kind {:type "string" :description "Only nodes of this kind"}
                       :limit {:type "integer" :description "At most this many nodes (default 20)"}} ["text"])
    :argv (fn [a] (cond-> ["graph" "find" (get a "text")]
                    (get a "kind") (into ["--kind" (get a "kind")])
                    (get a "limit") (into ["--limit" (str (get a "limit"))])))}
   {:name "kimun_graph_cycles" :read-only true
    :description "The node paths that close a cycle over the declared relations (optionally only `relation`)."
    :inputSchema (obj {:relation {:type "string" :description "Only this relation"}
                       :limit {:type "integer" :description "At most this many paths (default 20)"}})
    :argv (fn [a] (cond-> ["graph" "cycles"]
                    (get a "relation") (into ["--relation" (get a "relation")])
                    (get a "limit") (into ["--limit" (str (get a "limit"))])))}
   {:name "kimun_graph_path" :read-only true
    :description "Shortest path between two node IDs of the graph (undirected unless `directed`), optionally over one relation: {from, to, path, length}."
    :inputSchema (obj {:from {:type "string" :description "Source node ID"}
                       :to {:type "string" :description "Target node ID"}
                       :relation {:type "string" :description "Only this relation"}
                       :directed {:type "boolean" :description "Follow the relation directed"}} ["from" "to"])
    :argv (fn [a] (cond-> ["graph" "path" (get a "from") (get a "to")]
                    (get a "relation") (into ["--relation" (get a "relation")])
                    (true? (get a "directed")) (conj "--directed")))}
   {:name "kimun_graph_order" :read-only true
    :description "Dependency layers of the graph (first the nodes pointing at nothing, then those pointing only at earlier layers); a cycle fails with graph/cycle."
    :inputSchema (obj {:relation {:type "string" :description "Only this relation"}})
    :argv (fn [a] (cond-> ["graph" "order"]
                    (get a "relation") (into ["--relation" (get a "relation")])))}
   {:name "kimun_graph_components" :read-only true
    :description "Weakly connected components (largest first) and isolated nodes of the graph."
    :inputSchema (obj {:relation {:type "string" :description "Only this relation"}})
    :argv (fn [a] (cond-> ["graph" "components"]
                    (get a "relation") (into ["--relation" (get a "relation")])))}
   {:name "kimun_grep" :read-only true :raw true
    :description "Search project file contents (pure Clojure; no rg/grep subprocess): `pattern` is a regex unless `literal`, `glob` one or more include globs, `ignore_case`, `context` lines before/after, `limit` max matches. Git-ignored and binary files are skipped. Answers {:matches [{:path :line :column :text :before :after}] :files-searched :truncated} in path,line order. Read-only. (`:raw` because a pattern may start with `-`.)"
    :inputSchema (obj {:pattern {:type "string" :description "Regex (or fixed string with `literal`) to search for in file contents"}
                       :glob {:type "array" :items {:type "string"}
                              :description "Include globs in kimun's glob syntax; none: every project file"}
                       :literal {:type "boolean" :description "Treat pattern as a fixed string, not a regex"}
                       :ignore_case {:type "boolean" :description "Match case-insensitively"}
                       :context {:type "integer" :description "Lines of context before/after each match (default 0)"}
                       :limit {:type "integer" :description "Max matches; the answer says `truncated` when more exist"}} ["pattern"])
    :argv (fn [a] (cond-> ["grep"]
                    true (into (mapcat (fn [g] ["--glob" g]) (get a "glob")))
                    (true? (get a "literal")) (conj "--literal")
                    (true? (get a "ignore_case")) (conj "--ignore-case")
                    (get a "context") (into ["--context" (str (get a "context"))])
                    (get a "limit") (into ["--limit" (str (get a "limit"))])
                    true (into ["--" (get a "pattern")])))}
   {:name "kimun_search" :read-only true
    :description "Ranked lexical search (Okapi BM25, deterministic) over the graph's terms — not file text (that is kimun_grep): `query`, `k` max hits (default 10), `class` keeps terms that are the class, descend from it, or are instances of it (isa/rdf:type). Answers {:query :hits [{:id :title :score :tags}] :options}; :title prefers a declared title/label. Read-only."
    :inputSchema (obj {:query {:type "string" :description "Free-text query over term ids, titles, tags and their propositions"}
                       :k {:type "integer" :description "Max hits (default 10)"}
                       :class {:type "string" :description "Only terms that are, descend from, or are instances of this class"}} ["query"])
    :argv (fn [a] (cond-> ["search" (get a "query")]
                    (get a "k") (into ["--k" (str (get a "k"))])
                    (get a "class") (into ["--class" (get a "class")])))}   {:name "kimun_graph_similar" :read-only true
    :description "Nodes that share targets with `node` along the walked relations (default tagged_as), most shared first."
    :inputSchema (obj {:node {:type "string" :description "The node ID"}
                       :relation {:type "string" :description "Only this relation"}
                       :limit {:type "integer" :description "At most this many nodes (default 10)"}} ["node"])
    :argv (fn [a] (cond-> ["graph" "similar" (get a "node")]
                    (get a "relation") (into ["--relation" (get a "relation")])
                    (get a "limit") (into ["--limit" (str (get a "limit"))])))}
])

(defn- all-tools [ctx]
  (into tools (:extra-tools ctx)))

(defn- tool-named [ctx name] (first (filter #(= name (:name %)) (all-tools ctx))))

(defn- listed
  "The `tools/list` entry of a table entry."
  [{:keys [name description inputSchema read-only]}]
  {:name name :description description :inputSchema inputSchema
   :annotations {:readOnlyHint (boolean read-only)}})

;; ---------------------------------------------------------------- validation

(defn- type-ok? [{:keys [type items]} v]
  (case type
    "string" (string? v)
    "boolean" (boolean? v)
    "array" (and (sequential? v) (every? #(type-ok? items %) v))
    "integer" (integer? v)
    "number" (number? v)
    false))

(defn- option-like
  "The first string among `arguments` (loose, or inside an array) that starts with `-`, else nil:
   the CLI would take it as an option the schema does not declare."
  [arguments]
  (->> (vals arguments) (mapcat #(if (sequential? %) % [%]))
       (filter #(and (string? %) (str/starts-with? % "-"))) first))

(defn- invalid-arguments
  "A message when `arguments` do not fit the schema of `tool` (not an object, a name
   outside it, a missing required one, a wrong type, or the tool's own `:check`), else nil."
  [{:keys [inputSchema check raw]} arguments]
  (let [{:keys [properties required]} inputSchema
        known (set (map name (keys properties)))]
    (cond
      (not (map? arguments)) "`arguments` must be an object"
      :else (or (some #(when-not (known %) (str "unknown argument `" % "`")) (keys arguments))
                (some #(when-not (contains? arguments %) (str "missing argument `" % "`")) required)
                (some (fn [[k v]] (when-not (type-ok? (get properties (keyword k)) v)
                                    (str "argument `" k "` has the wrong type")))
                      arguments)
                (when-not raw
                  (when-let [v (option-like arguments)]
                    (str "value " (pr-str v) " starts with `-` and would be read as an option")))
                (when check (check arguments))))))

;; ----------------------------------------------------------------- JSON-RPC

(defn- result [id r] {"jsonrpc" "2.0" "id" id "result" r})

(defn- rpc-error
  ([id code message] {"jsonrpc" "2.0" "id" id "error" {"code" code "message" message}})
  ([id code message data] (assoc-in (rpc-error id code message) ["error" "data"] data)))

(defn- call-tool
  "The result of `tools/call` for a valid call: the envelope as JSON text, `isError` when it failed."
  [tool arguments {:keys [run env cwd]}]
  (let [env-res (if run
                  (:envelope (run ((:argv tool) arguments) (or env {}) (str cwd)))
                  (envelope/failure :mcp/no-runner "MCP ctx must provide :run" {} 5))]
    {"content" [{"type" "text" "text" (json/generate-string env-res {:pretty true})}]
     "isError" (not (:ok env-res))}))

(defn- dispatch-request
  "The response of request `method` with `params` for `id`; `ctx` is `{:run :env :cwd :version}`."
  [id method params ctx]
  (case method
    "initialize"
    (if-not (map? params)
      (rpc-error id -32602 "initialize needs params")
      (let [asked (get params "protocolVersion")]
        (result id {"protocolVersion" (if (contains? supported-versions asked) asked default-version)
                    "capabilities" {"tools" {}}
                    "serverInfo" {"name" "kimun" "version" (str (or (:version ctx) "unknown"))}})))

    "ping" (result id {})

    "tools/list" (result id {"tools" (mapv listed (all-tools ctx))})

    "tools/call"
    (let [name (when (map? params) (get params "name"))
          tool (when (string? name) (tool-named ctx name))
          arguments (if (and (map? params) (contains? params "arguments")) (get params "arguments") {})]
      (cond
        (not (map? params)) (rpc-error id -32602 "tools/call needs params")
        (nil? tool) (rpc-error id -32602 (str "unknown tool: " (pr-str name)))
        ;; a process extension validates its own arguments; a dead or silent one is
        ;; a typed -32603 and the server keeps serving (docs/v2/06 §mcp, 2026-12-15)
        (:extension tool)
        (try (result id ((requiring-resolve 'kimun.mcp.extension/call!) (:extension tool) name arguments))
             (catch clojure.lang.ExceptionInfo e
               (if (= :mcp/extension-failed (:type (ex-data e)))
                 (rpc-error id -32603 (ex-message e)
                            {"type" "mcp/extension-failed" "extension" (:extension (ex-data e))})
                 (throw e))))
        :else (if-let [msg (invalid-arguments tool arguments)]
                (rpc-error id -32602 (str name ": " msg))
                (result id (call-tool tool arguments ctx)))))

    (rpc-error id -32601 (str "method not found: " method))))

(defn handle-message
  "The response (a map with string keys) to the parsed JSON-RPC message `msg`, or nil
   when none is due: notifications (no `id`) and responses from the client are never answered."
  [msg ctx]
  (cond
    (not (map? msg)) (rpc-error nil -32600 "invalid request: a single JSON object is expected")
    (not (contains? msg "method"))
    (when (and (contains? msg "id") (not (or (contains? msg "result") (contains? msg "error"))))
      (rpc-error (get msg "id") -32600 "invalid request: no method"))
    (not (string? (get msg "method"))) (when (contains? msg "id") (rpc-error (get msg "id") -32600 "invalid request: method must be a string"))
    (not (contains? msg "id")) nil
    :else (dispatch-request (get msg "id") (get msg "method") (get msg "params") ctx)))

(defn handle-line
  "The line to answer for the input `line` (one JSON-RPC message), or nil when nothing is
   answered. Invalid JSON is the error -32700. Never throws on a message: an exception
   in a tool is a -32603 response (for a request) and nil (for a notification)."
  [line ctx]
  (let [parsed (try {:msg (json/parse-string line)} (catch #?(:clj Exception :cljs :default) _ {:error true}))]
    (when-let [response (if (:error parsed)
                          (rpc-error nil -32700 "parse error")
                          (try (handle-message (:msg parsed) ctx)
                               (catch #?(:clj Throwable :cljs :default) e
                                 (when (and (map? (:msg parsed)) (contains? (:msg parsed) "id"))
                                   (rpc-error (get (:msg parsed) "id") -32603 (str "internal error: " (ex-message e)))))))]
      (json/generate-string response))))

