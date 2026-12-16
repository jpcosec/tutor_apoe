(ns kimun.ops.sdk.catalog
  "The catalog of the Kernel SDK: one entry per function `make-sdk-fns` exposes, with its
   arguments and what it does (`sdk-catalog`, the help of the REPL and of MCP)."
  (:require [kimun.base.interface.ref :as ref]
            [kimun.session.interface.repl :as repl]
            [kimun.declare.interface.authoring :as authoring]
            [kimun.notation.interface.notation :as notation]
            [kimun.support.interface.support :as support]
            [kimun.declare.interface.declare :as declare]))

(def entries
  "Structured catalog of S-expression SDK functions beyond core `repl/help-entries`."
  [{:name "sdk-catalog"
    :signature "(sdk-catalog)"
    :category "meta"
    :read-only true
    :doc "Return structured metadata for all Kernel REPL and SDK S-expression forms."
    :example "(sdk-catalog)"}
   {:name "list-files"
    :signature "(list-files) | (list-files pattern)"
    :category "files"
    :read-only true
    :doc "List project files relative to root (git-tracked + untracked), optionally filtered by glob pattern."
    :example "(list-files \"src/**/*.cljc\")"}
   {:name "grep"
    :signature "(grep pattern) | (grep pattern {:literal bool :ignore-case bool :glob glob-or-globs :context n :limit n})"
    :category "files"
    :read-only true
    :doc "Search project file contents (pure Clojure; no rg/grep subprocess): pattern is a regex unless :literal true, :glob one or more include globs in kimun's glob syntax, :ignore-case, :context N lines before/after, :limit N matches. Honors git ignore (tracked + untracked non-ignored, as list-files) and skips binary files. Answers {:matches [{:path :line :column :text :before [..] :after [..]}] :files-searched n :truncated bool} in path,line order; :truncated true when :limit cut matches. A bad regex or bad option is :cli/usage. Read-only."
    :example "(grep \"declare\" {:glob \"kimun/**/*.clj\" :limit 10})"}
   {:name "read-file"
    :signature "(read-file path)"
    :category "files"
    :read-only true
    :doc "Safely read a project file as {:path :kind :content :line-count}."
    :example "(read-file \"README.md\")"}
   {:name "anchors"
    :signature "(anchors) | (anchors {:path p :since commit})"
    :category "anchors"
    :read-only true
    :doc "Resolve all declared and reader anchors against workspace files (optionally filtered by :path or diffed against :since). A row whose proposition another one :replaces (reanchor!) carries :replaced true."
    :example "(anchors {:path \"src/kimun/kernel/graph/db.cljc\"})"}
   {:name "check-types"
    :signature "(check-types)"
    :category "typing"
    :read-only true
    :doc "Validate all universal type bindings across Markdown docs, sections, spans, code defs, and docstrings."
    :example "(check-types)"}
   {:name "type-report"
    :signature "(type-report)"
    :category "types"
    :read-only true
    :doc "The universal types of the live session in one answer: {:types (registered types) :bindings (typed nodes) :validation (the check-types result)}."
    :example "(type-report)"}
   {:name "compact-ast"
    :signature "(compact-ast path) | (compact-ast path {:min-run n})"
    :category "ast"
    :read-only true
    :doc "Prune ungoverned body lines and collapse homogeneous runs for a project file."
    :example "(compact-ast \"src/kimun/kernel/graph/db.cljc\")"}
   {:name "infer-structure"
    :signature "(infer-structure path)"
    :category "ast"
    :read-only true
    :doc "Infer format, frontmatter keys, heading skeleton, and signature hash for path."
    :example "(infer-structure \"README.md\")"}
   {:name "cluster-structures"
    :signature "(cluster-structures pattern)"
    :category "ast"
    :read-only true
    :doc "Cluster files matching glob pattern by inferred structural signature hash."
    :example "(cluster-structures \"docs/**/*.md\")"}
   {:name "preview"
    :signature "(preview) | (preview paths)"
    :category "generate"
    :read-only true
    :doc "Render (generated ...) recipes in memory without touching disk."
    :example "(preview)"}
   {:name "graph-data"
    :signature "(graph-data) | (graph-data {:relation r :kind k :limit n})"
    :category "graph"
    :read-only true
    :doc "Project the live Kernel DB onto graph {:nodes :edges :stats} for visualization and analytics."
    :example "(graph-data {:limit 100})"}
   {:name "graph-cycles"
    :signature "(graph-cycles) | (graph-cycles {:relation r :limit n})"
    :category "graph"
    :read-only true
    :doc "Detect simple directed cycles in the Kernel DB graph."
    :example "(graph-cycles)"}
   {:name "graph-neighborhood"
    :signature "(graph-neighborhood id) | (graph-neighborhood id {:depth n :direction \"both\"})"
    :category "graph"
    :read-only true
    :doc "Return reachable node IDs around id within depth hops."
    :example "(graph-neighborhood \"term:KernelDocstring\" {:depth 2})"}
   {:name "graph-central"
    :signature "(graph-central) | (graph-central {:metric \"pagerank\" :limit n})"
    :category "graph"
    :read-only true
    :doc "Rank central nodes in the Kernel DB graph using pagerank, degree, in_degree, out_degree, or betweenness."
    :example "(graph-central {:metric \"degree\" :limit 10})"}
   ;; ---- graph analysis, text links and concept members (como-funciona.md §4 points 11-12)
   {:name "members-under"
    :signature "(members-under concept)"
    :category "graph"
    :read-only true
    :doc "The members of a concept or class and of every concept under it, sorted: the A of each isa/rdf:type proposition whose B falls under the concept by the dotted hierarchy, rdfs:subClassOf, skos:broader/narrower (transitively) or skos:exactMatch (kimun.lib.typing.members)."
    :example "(members-under \"UI.view\")"}
   {:name "graph-path"
    :signature "(graph-path from to) | (graph-path from to {:directed true :relations [r]})"
    :category "graph"
    :read-only true
    :doc "Shortest path [from ... to] between two node ids of the Kernel DB graph, or nil (sldb graph_path). Undirected unless :directed; walks the authored relations unless :relations (or :relation) names others, \"*\" for all."
    :example "(graph-path \"term:A\" \"term:B\")"}
   {:name "graph-order"
    :signature "(graph-order) | (graph-order {:relations [r]})"
    :category "graph"
    :read-only true
    :doc "Dependency layers of the Kernel DB graph (sldb graph_order): first the nodes pointing at nothing, then those pointing only at earlier layers. Fails with graph/cycle when the relations walked are not acyclic."
    :example "(graph-order {:relation \"requires-ns\"})"}
   {:name "graph-components"
    :signature "(graph-components) | (graph-components {:relations [r] :node-types [t]})"
    :category "graph"
    :read-only true
    :doc "Weakly connected components (largest first) and isolated nodes of the Kernel DB graph (sldb graph_components): {:components [[id ...] ...] :isolated [id ...]}."
    :example "(graph-components)"}
   {:name "graph-similar"
    :signature "(graph-similar id) | (graph-similar id {:relations [r] :limit n :node-types [t]})"
    :category "graph"
    :read-only true
    :doc "Nodes that share targets with id along the relations walked (default the authored ones), as [[id shared-count] ...], most shared first (sldb graph_similar)."
    :example "(graph-similar \"term:A\" {:relation \"isa\"})"}
   {:name "links-recover"
    :signature "(links-recover path) | (links-recover path {:depth n})"
    :category "links"
    :read-only true
    :doc "The [[links]], ![[transclusions]] and [pred:: [[links]]] of a project Markdown file, each resolved or not (sldb documents_links_resolve / docs recover): {:root :path :links [{:target :kind :resolved :path :source :predicate :reason}] :unresolved [target ...]}. A target resolves to the project file whose name without extension it is, else to the path next to the document, else to the path from the root; a #Section suffix is ignored for resolving. With :depth > 1 resolved targets are followed."
    :example "(links-recover \"README.md\")"}
   {:name "links-lint"
    :signature "(links-lint) | (links-lint pattern)"
    :category "links"
    :read-only true
    :doc "Broken [[links]] across the project Markdown files matching pattern (default **/*.md) (sldb links_lint): {:count n :problems [{:doc :kind \"links/unresolved\" :target :reason :predicate}]}; :reason is missing or ambiguous."
    :example "(links-lint \"docs/**/*.md\")"}
   {:name "sections-find"
    :signature "(sections-find query) | (sections-find query {:limit n :path-prefix p})"
    :category "search"
    :read-only true
    :doc "Find Markdown sections matching query by phrase and normalized heading tokens across the project."
    :example "(sections-find \"Goal\")"}
   {:name "text-search"
    :signature "(text-search query) | (text-search query {:case-sensitive? bool :regex? bool :path-prefix p :limit n})"
    :category "search"
    :read-only true
    :doc "Deterministic line-level text or regex search across workspace files."
    :example "(text-search \"compact-dir!\")"}
   {:name "corpus-rank"
    :signature "(corpus-rank query) | (corpus-rank query {:limit n :path-prefix p :graph-boost x})"
    :category "search"
    :read-only true
    :doc "Rank project documents by Okapi BM25 combined with neighbor score propagation along Kernel DB graph edges."
    :example "(corpus-rank \"datalevin compact\" {:limit 10})"}
   {:name "operational-value"
    :signature "(operational-value prop-id) | (operational-value prop-id {:context c})"
    :category "query"
    :read-only true
    :doc "G's operational value of a fact (D-G, 2026-12-15): a SHACL-derived index, never asserted. :true when a shape of the context covers (R A B) (targets A, has sh:property with sh:path R) and pySHACL reports no sh:Violation on it; :false with any violation; :unknown when no shape covers it. Answers {:value :results :shapes :context}."
    :example "(operational-value \"prop:0d19…\")"}
   {:name "search-eval"
    :signature "(search-eval questions) | (search-eval questions {:k n :class c :depth d})"
    :category "search"
    :read-only true
    :doc "Evaluates search-terms against a question set [{:id :question :expected_atom_ids [...] :expected_tags [...]}]: per question {:id :rank :top :tag-hit?}, aggregate {:n :hit-at-1 :hit-at-k :mrr :tag-hit-at-k}; questions without expected ids are out of coverage and report :max-score. CLI: kimun search --eval FILE.yaml."
    :example "(search-eval [{:id \"q1\" :question \"qué es una acción\" :expected_atom_ids [\"atom-action\"]}] {:k 5})"}
   {:name "search-terms"
    :signature "(search-terms query) | (search-terms query {:k n :class c})"
    :category "search"
    :read-only true
    :doc "Ranked lexical search (Okapi BM25, deterministic) over the graph's terms: [{:id :title :score :tags}], :tags are the term's ancestors; :class keeps only terms that are or descend from it."
    :example "(search-terms \"datalevin store\" {:k 5 :class \"kimun.session/Engine\"})"}
   ;; ---- end graph analysis, text links and concept members
   {:name "decompose-doc"
    :signature "(decompose-doc path)"
    :category "authoring"
    :read-only true
    :doc "Decompose a Markdown, Clojure, or text file into ordered blocks with Kimun locators, AST outline, anchors, and types. The anchors are measured as certainty measures them: resolved now and compared with the commit of stores seen (else HEAD) in a git repository; a re-anchored row that differs from that commit carries :pending true."
    :example "(decompose-doc \"README.md\")"}
   {:name "recompose-doc"
    :signature "(recompose-doc kind blocks)"
    :category "authoring"
    :read-only true
    :doc "Recompose edited block maps back into canonical file text."
    :example "(recompose-doc \"markdown\" [{:content \"# Hola\"} {:content \"Texto.\"}])"}
   {:name "write-file!"
    :signature "(write-file! path content) | (write-file! path content {:expected-hash h :base seen-text})"
    :category "authoring"
    :read-only false
    :doc "Atomically write content to a project-confined path (blocked in --read-only mode). With :expected-hash (the :content-hash of decompose-doc) and the file changed on disk: with :base (the :content that was read) the edit is merged by lines over the current file, keeping changes made elsewhere, and fails with authoring/conflict (data :conflicts, each {:base-from :base-to :ours :theirs}) without writing when both touched the same lines; without :base it fails with authoring/conflict without writing. A kimun/**/*.clj path is checked first: if the project's declarations would no longer read with the new content, the declare/* error propagates and nothing is written. Returns {:path :kind :bytes :line-count :merged :written true :document} (:merged true when a merge was written), :document being the decompose-doc of the written file (its :content-hash chains a second write)."
    :example "(write-file! \"notes/demo.md\" \"# Demo\\n\")"}
   {:name "edit-file!"
    :signature "(edit-file! path [{:old s :new s :replace-all? bool} ...] {:expected-hash h :actor a :reason r :group g})"
    :category "authoring"
    :read-only false
    :doc "Apply exact replacements to an existing file, atomically and through the provenance funnel (like write-file!: the answer carries :activity, and revert! undoes it). :expected-hash (the :content-hash of the read) is required; a mismatch fails with authoring/conflict and writes nothing. Every :old is matched against the same snapshot: exactly once (unless the edit carries :replace-all?), else edit/ambiguous; not found is edit/missing; overlapping spans are edit/overlap — always naming the edit index, and a failing edit writes nothing. When the exact match fails, fallbacks are tried in order, each still unique: :line-trimmed, :whitespace-normalized, :indentation-flexible, :typographic (quotes/dashes to ASCII); the answer's :matchers names the matcher each edit used. A fallback span with more than twice the lines of :old is refused (edit/span-too-large). Returns {:path :kind :bytes :line-count :written true :document :activity :matchers [...] :replacements n :diff}."
    :example "(edit-file! \"notes/demo.md\" [{:old \"Parrafo.\" :new \"Parrafo nuevo.\"}] {:expected-hash h})"}
   {:name "save-blocks!"
    :signature "(save-blocks! path blocks) | (save-blocks! path blocks {:expected-hash h :base seen-text})"
    :category "authoring"
    :read-only false
    :doc "Recompose and atomically save edited blocks to path, reloading Kernel DB if under kimun/. With :expected-hash and :base it merges or fails as write-file! does. A kimun/**/*.clj path is checked first: if the project's declarations would no longer read with the new content, the declare/* error propagates and nothing is written. Returns {:path :kind :bytes :line-count :merged :written true :document} (:merged true when a merge was written), :document being the decompose-doc of the written file (its :content-hash chains a second write)."
    :example "(save-blocks! \"notes/demo.md\" [{:content \"# Demo\"}])"}
   {:name "save-many!"
    :signature "(save-many! entries) | (save-many! entries {:actor actor})"
    :category "authoring"
    :read-only false
    :doc "Atomically save multiple [{:path p :content s}] or [{:path p :blocks b}] entries in one batch, running :before-write hooks on every file before writing and applying a single incremental reload."
    :example "(save-many! [{:path \"notes/a.md\" :content \"# A\\n\"} {:path \"notes/b.md\" :content \"# B\\n\"}])"}
   {:name "declare-add!"
    :signature "(declare-add! to-file form) | (declare-add! to-file form {:context ns-name :expected-hash h :by author :reason why})"
    :category "authoring"
    :read-only false
    :doc "Validate and atomically append a Clojure declaration form under kimun/*.clj, then reload the session; a missing to-file is created with an (ns ...) named after its path. With :expected-hash and to-file changed on disk, the form is appended to the file as it is now (other changes are kept) and the answer has :merged true; if the current file no longer reads, the declare/* error propagates and nothing is written. With :by (a non-blank string, the author) the form is written as ^{:by author :at <ISO instant now>} form, so its propositions are :how :declared :by author; with :reason (and :replaces, a proposition id) too, non-blank strings, the metadata also carries them, and so do its propositions as read; without :by no metadata is written. Returns :content-hash, the hash of to-file afterwards, to chain a second write."
    :example "(declare-add! \"kimun/types.clj\" '(type-of (at \"README.md\") Doc))"
    }
   {:name "assert!"
    :signature "(assert! {:r r :a a :b b} {:by author :actor author :reason why :group g :context ctx|:to file}) | (assert! r a b [opts])"
    :category "authoring"
    :read-only false
    :doc "Persist a proposition asserted in the session: validate {:r :a :b} (a declared relation; symbols are terms) and declare (r a b) in the declaration file of the proposition's context (kimun/<context path>.clj, created with (ns ctx \"…\") when missing; :context or :to override), signed ^{:by author :at now :reason …} through the K1 activity funnel (op :assert!). It survives reload! like any declaration; assert-prop, by contrast, is session-only scratch and reload! drops it. :by/:actor, :reason and :group pass to the activity; the answer is the declare-add! answer (:file :form :added :content-hash :activity) plus :persisted true, :id and :proposition."
    :example "(assert! {:r 'explica :a 'guia.intro :b 'demo.core} {:by \"jp\" :reason \"reviewed\"})"}
   {:name "retract!"
    :signature "(retract! prop-id) | (retract! prop-id {:by author :actor author :reason why :group g})"
    :category "authoring"
    :read-only false
    :doc "Retract a persisted proposition by id (with or without the prop: prefix): remove the form that declares it from its kimun/*.clj file (declare remove, through the K1 funnel, op :retract!) and reload, so the removal holds after reload!. A proposition that lives only in the session (assert-prop scratch, :calculated) fails with :persist/not-persisted and nothing is written. :by/:actor, :reason and :group pass to the activity; the answer carries :retracted, :removed true, :file, :propositions and :activity."
    :example "(retract! \"prop:<id>\" {:reason \"withdrawn\"})"}
   {:name "activities"
    :signature "(activities) | (activities {:group g :actor a :path p :since iso})"
    :category "authoring"
    :read-only true
    :doc "List the provenance activities of the project (every write recorded by the funnel: :id :actor :op :at :reason? :group? :reverts? :entries), oldest first, optionally filtered by :group, :actor, :path or :since (ISO instant, inclusive)."
    :example "(activities {:group \"import\"})"}
   {:name "activity"
    :signature "(activity id)"
    :category "authoring"
    :read-only true
    :doc "The activity with the given id (:write/not-found when there is none)."
    :example "(activity \"<id>\")"}
   {:name "delete-file!"
    :signature "(delete-file! path) | (delete-file! path {:actor a :reason r :group g})"
    :category "authoring"
    :read-only false
    :doc "Delete a project file (or a file under a declared external root) through the provenance funnel: the deletion is an activity and can be reverted. Returns {:activity act} merged like other writes."
    :example "(delete-file! \"notes/old.md\")"}
   {:name "revert!"
    :signature "(revert! id) | (revert! [id...]) | (revert! {:group g}) | (revert! target {:actor a :reason r})"
    :category "authoring"
    :read-only false
    :doc "Revert an activity, a list of activities, or a whole :group (LIFO). Every entry is validated first (current state must equal the recorded :after); a mismatch raises :write/conflict with a unified diff per file and writes nothing. Reverting an already-reverted activity writes nothing and answers {:status :already-reverted :already-reverted [ids]}. The revert is itself an activity with :reverts."
    :example "(revert! {:group \"import\"})"}
   {:name "generate!"
    :signature "(generate!) | (generate! {:check true})"
    :category "generate"
    :read-only false
    :doc "Run (generated ...) writers (or check diffs when {:check true})."
    :example "(generate! {:check true})"}
   {:name "ref"
    :signature "(ref s) | (ref m)"
    :category "refs"
    :read-only true
    :doc "Parse a canonical reference string (term, at:, doc:, files:, generated:, prop:, rel:, view:) into {:kind ...}, or render such a map back to its string."
    :example "(ref \"at:src/kimun/kernel/graph/db.cljc#[{:ns \\\"kimun.kernel.graph.db\\\"}]\")"}
   {:name "resolve-ref"
    :signature "(resolve-ref s)"
    :category "refs"
    :read-only true
    :doc "Resolve a reference against the live session: {:ref :kind :label :origin :exists :types :views} plus :status (:resolved|:changed|:missing) for anchors and :doc for a declared view; fails with ref/unknown when it names nothing."
    :example "(resolve-ref \"RingZeroNamespace\")"}
   {:name "view-data"
    :signature "(view-data spec) | (view-data name)"
    :category "views"
    :read-only true
    :doc "Subgraph of a view: spec {:focus ref :depth n :direction :out|:in|:both}, {:query datalog} or {:hierarchy prefix}, with optional :relations, :types and :limit (default 200); or the name of a (def-view ...). Returns {:spec :nodes :edges :groups :truncated} (+ :rows for a query); each node has its :parent in the dotted hierarchy and each edge its :relation-ancestors."
    :example "(view-data {:focus \"RingZeroNamespace\" :depth 1})"}
   {:name "views"
    :signature "(views)"
    :category "views"
    :read-only true
    :doc "List the views declared with (def-view name \"doc\" spec) in kimun/*.clj: [{:name :doc :spec :context :at}]."
    :example "(views)"}
   {:name "notations"
    :signature "(notations)"
    :category "views"
    :read-only true
    :doc "List the notations a view can be drawn with: the ten builtin (spec2viz's eight, mindmap, hierarchy) and kimun/notations/*.edn of the project, which replace a builtin of the same id: [{:id :title :diagram_type :level :layout :origin}]."
    :example "(notations)"}
   {:name "render-view"
    :signature "(render-view spec-or-name) | (render-view spec-or-name notation)"
    :category "views"
    :read-only true
    :doc "Draw a view with a notation (spec2viz notation contract §11): {:spec :title :diagram_type :notation :palette :level :layout :nodes :links :fragments :skipped :legend}. The view is a spec map or the name of a (def-view ...); the notation defaults to hierarchy for a :hierarchy spec and component otherwise. Fails with notation/unknown, notation/invalid or notation/no-glyph."
    :example "(render-view {:hierarchy \"UI\"} \"hierarchy\")"}
   {:name "export-spec"
    :signature "(export-spec spec-or-name notation)"
    :category "views"
    :read-only true
    :doc "The specIR spec YAML (a string) of a view drawn with a notation: statechart -> state, uml-class -> class, component -> component, activity -> activity. id is the declared view name sanitized to [a-z0-9-] (else kimun-view), title its doc (else the focus label, else the id), version \"1\"; validate it with `sldb notations validate FILE`. Fails with notation/unknown, export/unsupported (a notation without a spec type) or export/empty."
    :example "(export-spec {:focus \"Machine\" :depth 2} \"statechart\")"}
   {:name "export-check"
    :signature "(export-check spec-or-name notation)"
    :category "views"
    :read-only true
    :doc "Export a view drawn with a notation (as export-spec) and check it by reading the YAML back: {:yaml :projection {:rules :conserves :check :roundtrip :lost {:nodes [view ids not in the spec] :edges [[source relation target] of the view not in the spec]}}}. Nodes match by their spec id, relations by relation_type from source to target. Fails as export-spec."
    :example "(export-check {:focus \"Machine\" :depth 2} \"statechart\")"}
   {:name "export-rdf"
    :signature "(export-rdf) | (export-rdf {:format :turtle|:trig :contexts [ctx ...]})"
    :category "semantic"
    :read-only true
    :doc "Compile the session to Turtle (default) or TriG with the public, deterministic rules of kimun.lib.rdf.turtle/rules (same bytes for the same session): each proposition (R A B) a triple in the named graph urn:kimun:context:<context>; type-of rdf:type; relation rdf:Property with rdfs:comment; its provenance by reification in urn:kimun:context:kimun.provenance (kimun:how, prov:wasAttributedTo the author, prov:wasGeneratedBy a reading when :observed, prov:wasRevisionOf for :replaces); typed literals as XSD; each anchor (at path locator) of a part of a file an oa:SpecificResource with oa:hasSource its file and, when it resolves now, an oa:TextQuoteSelector (oa:exact, the full text of its lines) and an oa:FragmentSelector (rdf:value line=s,e, RFC 5147). :contexts keeps only those contexts. What has no rule is listed in :lost as {:what :id :reason}; Turtle joins the graphs and says so in :lost. Returns {:format :text :triples :lost}."
    :example "(export-rdf {:format :trig})"}
   {:name "export-rdf-check"
    :signature "(export-rdf-check) | (export-rdf-check {:format :turtle|:trig :contexts [ctx ...]})"
    :category "semantic"
    :read-only true
    :doc "Compile the session as export-rdf and as plain N-Quads (kimun.lib.rdf.turtle/compile-nquads), read both in the semantic adapter (rdflib) and compare them graph by graph by isomorphism. Returns {:isomorphic bool :triples n :only-turtle [N-Quads lines only in the Turtle/TriG] :only-reference [lines only in the N-Quads] :lost}. Fails with semantic/unavailable (run `bb semantic-env`), semantic/timeout, semantic/process-died or semantic/parse-error."
    :example "(export-rdf-check {:format :trig})"}
   {:name "semantic-health"
    :signature "(semantic-health)"
    :category "semantic"
    :read-only true
    :doc "Start (or reuse) the long-lived semantic adapter (adapters/semantic/, python -m kimun_semantic over stdio) and return its health: {:python :rdflib :owlrl :pyshacl :pyoxigraph :pid}. Fails with semantic/unavailable when its interpreter ($KIMUN_SEMANTIC_PYTHON, else adapters/semantic/.venv/bin/python) is missing."
    :example "(semantic-health)"}
   {:name "sparql"
    :signature "(sparql query) | (sparql query {:contexts #{...} :limit 1000})"
    :category "semantic"
    :read-only true
    :doc "Run a read-only SPARQL query (SELECT, ASK, CONSTRUCT, DESCRIBE) via pyoxigraph over the deterministic TriG projection of the live session. Returns {:form :vars/:rows/:boolean/:triples :looked {:projected-at :contexts :triples :engine :lost}} (+ :truncated true when SELECT rows exceed :limit, default 1000). Rejects updates with sparql/read-only and syntax errors with sparql/query-error."
    :example "(sparql \"SELECT ?a ?b WHERE { ?a ?r ?b } LIMIT 5\")"}
   {:name "vocab-overlaps"
    :signature "(vocab-overlaps) | (vocab-overlaps {:prefixes [...]})"
    :category "semantic"
    :read-only true
    :doc "Measure local-name and English-label overlaps across compiled vocab.* contexts (or those named in :prefixes), returning [{:key :terms [{:ref :kind :label}] :asserted [...]}] sorted by :key."
    :example "(vocab-overlaps {:prefixes [\"dc\" \"dcterms\"]})"}
   {:name "pkg-check"
    :signature "(pkg-check) | (pkg-check {:ring N})"
    :category "packages"
    :read-only true
    :doc "Discover, validate, and topologically resolve bundled (`resources/kimun/vocab/packages`), project (`kimun/packages`), and locked (`kimun.lock.edn`) packages strictly by ring (1 -> 2 -> 3 -> 4), checking ring monotonicity, allowed capabilities, quarantine rules, cycles outside Ring 1, and entry SHA-256 hashes. Optional `:ring` filters the returned `:packages` and `:order`."
    :example "(pkg-check)"}
   {:name "reason"
    :signature "(reason) | (reason {:profile :rdfs|:owlrl})"
    :category "semantic"
    :read-only false
    :doc "Export the live session without prior owlrl assertions to TriG, run owlrl (profile :owlrl default or :rdfs) through the semantic adapter, retract prior owlrl assertions, and assert the inferred propositions as :calculated :by \"owlrl <version>\" in context kimun.reasoned (skipping any proposition marked with correct!)."
    :example "(reason)"}
   {:name "correct!"
    :signature "(correct! prop-id reason) | (correct! prop-id reason {:by author :to file})"
    :category "semantic"
    :read-only false
    :doc "Mark a :calculated proposition prop-id as corrected in kimun/corrections.clj via (correction prop:<id> reason) so subsequent (reason) runs exclude it. Fails with action/no-reason, action/unknown-proposal, or action/not-calculated."
    :example "(correct! (:id p) \"false positive\")"}
   {:name "validate-shapes"
    :signature "(validate-shapes) | (validate-shapes shape-name)"
    :category "semantic"
    :read-only true
    :doc "Validate the live session's def-type and direct sh:NodeShape constraints against resolved anchors and targets using pySHACL via the semantic adapter, returning {:engine :conforms :results [{:type \"sh:ValidationResult\" :focus :path :value :severity :source-shape :constraint :message}]}."
    :example "(validate-shapes)"}
   {:name "certainty"
    :signature "(certainty) | (certainty ref)"
    :category "support"
    :read-only true
    :doc "How firmly each node stands on its anchors, calculated now and never stored (principle 7). The supports of a node are the at: anchors joined to it by a proposition in either direction, each :missing when it is not found now, else :changed or :resolved against the stored fingerprint: the commit of stores seen (.kimun/seen.edn), else HEAD (no comparison outside a git repository). A re-anchored support found now but different from that commit is :pending (mark it seen with stores seen, or commit). Without arguments {ref -> :firm|:moved|:loose} for every node with supports (:firm all resolved, :moved some resolved and some not, :loose none resolved); a node without supports is absent. With ref {:ref :state :supports [{:ref :status :pending?}]} plus :pending true when it is not firm only because of pending supports, or nil when it has no supports."
    :example "(certainty \"Decision\")"}
   {:name "consequences"
    :signature "(consequences) | (consequences ref)"
    :category "support"
    :read-only true
    :doc "Where a change goes: from every node whose certainty is not :firm, the nodes with a path from it over the propositions that are not anchor relations (both directions, breadth first, no repeats): [{:from ref :state :reaches [refs]}]. With ref, only from that node (empty when it is firm or has no supports)."
    :example "(consequences)"}
   {:name "reanchor!"
    :signature "(reanchor! {:node ref :at \"at:...\" :reason s :to file :old \"at:...\" :by author})"
    :category "support"
    :read-only false
    :doc "Review a node: declare (as declare-add!) a new proposition joining it to the new anchor :at with the relation of its old anchor relation (the first standing proposition, by :id, joining the node to an anchor, or to the anchor :old when given; same side), written as ^{:by author :at <now> :reason s :replaces <old id>} form. The old declaration stays written; a proposition another one :replaces no longer supports anything, so certainty counts the new anchor instead. :to defaults to the file that declares the old proposition; :by to KIMUN_AUTHOR, git user.name or \"kimun-sdk\". Fails with support/no-reason (missing or blank :reason), support/bad-anchor, support/no-anchor (the node has no anchor relation), support/bad-node or support/unsupported-node. Returns the declare-add! answer plus :replaces (the id of the old proposition)."
    :example "(reanchor! {:node \"Decision\" :at \"at:docs/a.md#[[\\\"Doc\\\"] {:type :paragraph :n 1}]\" :reason \"the paragraph moved\"})"}
   {:name "hooks"
    :signature "(hooks)"
    :category "action"
    :read-only true
    :doc "List the hooks declared with (def-hook name \"doc\" {:on #{:manual :before-write :anchor-changed :contribution} :when datalog :effect :calculate|:observe|:propose|:reject|:decide :scope :calculate|:write-inside :run (fn [ctx] ...)}) in kimun/*.clj: [{:name :doc :on :when :effect :scope :by :context :at}] sorted by name (:by nil is «sin autor»). A :when that declares :in $ ?subject receives the subject of the event. :observe, :propose and :decide hooks must have :scope :calculate (else action/out-of-scope). A :decide hook is the contribution policy (see contribute!): its :on is #{:contribution}, and at most one is declared."
    :example "(hooks)"}
   {:name "run-hook"
    :signature "(run-hook name) | (run-hook name subject)"
    :category "action"
    :read-only false
    :doc "Fire a hook by hand (its :on must contain :manual). With a :when that answers nothing it does not run: {:status :skipped :reason :condition-false}. Its code gets {:event :manual :subject :db-summary}. A :calculate hook answers {:status :calculated :propositions [...]}: those propositions are added to the live session only (never to kimun/*.clj; reload! drops them) with :how :calculated and :by \"hook <name> (declared by <author>)\"; adding is blocked in --read-only mode. A :reject hook answers {:status :rejected :reason s} or {:status :passed}. Fails with action/unknown-hook, action/not-triggered, action/bad-result, action/out-of-scope or action/failed. A :before-write hook runs on every write (write-file!, save-blocks!, declare-add!, generate!) after the declarations check, in name order, its code getting {:event :before-write :subject path :text final-text :db-summary}: if one rejects, the write fails with action/rejected (data :hook :reason :subject) and the file is left as it was; what a :calculate one calculates is added to the session after the write."
    :example "(run-hook \"cuenta-explica\" \"guide.md\")"}
   {:name "react"
    :signature "(react)"
    :category "action"
    :read-only false
    :doc "Compute certainty exactly as (certainty) does, then run the :anchor-changed hooks once per node whose state is :moved or :loose (nodes by reference, hooks by name), the node as the subject; their code gets {:event :anchor-changed :subject ref :certainty state :db-summary}. Returns {:certainty {ref state} :hooks [run-hook answers, each with :subject and :certainty]}. What they calculate (:calculated), observe (:observed) or propose (:proposed) is added to the live session only, blocked in --read-only mode. (certainty) and every query never fire a hook. An :observe hook answers {:observed [{:r :a :value}]}: a value that is (at ...) is the endpoint and carries :fingerprint, the hash anchoring gives of that part now (action/bad-result when it does not resolve). A :propose hook answers {:propositions [[r a b] ...] :why s}: proposals with :id, :how :proposed, :by the hook and :why, also appended as :proposed events (:author-kind :hook) to kimun/contributions.edn unless that hook's proposal is already pending."
    :example "(react)"}
   {:name "proposals"
    :signature "(proposals)"
    :category "action"
    :read-only true
    :doc "The pending proposals, read from the contribution log kimun/contributions.edn (they survive reload!): [{:id :r :a :b :context :by :why :probability :author-kind}] in the order they were first proposed, :author-kind :hook (a :propose hook of react or run-hook) or :model (contribute!), :probability only when the author gave one. A proposal is pending while no :accepted, :dismissed or :replaced event of its :id follows its :proposed one; proposed twice, it keeps its first author. An unreadable log is action/bad-log with the :line."
    :example "(proposals)"}
   {:name "accept-proposal"
    :signature "(accept-proposal id) | (accept-proposal id {:to file :by author})"
    :category "action"
    :read-only false
    :doc "Declare a pending proposal: declare-add! of its (r a b) into :to (default: the kimun/*.clj file of the hook that proposed it, or of the proposal's context, kimun/contributions.clj for a model's), written as ^{:by author :at <now> :reason \"accepted proposal <id>\"} form, through the before-write hooks; the target's ns gets (:require [ctx]) when the relation lives in another context. :by defaults to KIMUN_AUTHOR, git user.name or \"kimun-sdk\". Appends the event :accepted to kimun/contributions.edn and adds (action/accepted prop:<id> author) to the session; what lived only in the session survives the reload. Fails with action/unknown-proposal or the declare-add! errors. Returns the declare-add! answer plus :accepted and :by."
    :example "(accept-proposal (:id (first (proposals))))"}
   {:name "dismiss-proposal"
    :signature "(dismiss-proposal id reason) | (dismiss-proposal id reason {:by author})"
    :category "action"
    :read-only false
    :doc "Dismiss a pending proposal without deleting it: appends the event :dismissed (with the reason and the author, as accept-proposal) to kimun/contributions.edn and adds (action/dismissed prop:<id> reason) to the live session. Fails with action/unknown-proposal or action/no-reason. Returns {:dismissed id :by :reason}."
    :example "(dismiss-proposal (:id (first (proposals))) \"no aplica\")"}
   {:name "replace-proposal"
    :signature "(replace-proposal id {:r :a :b} reason) | (replace-proposal id {:r :a :b} reason {:by author :to file})"
    :category "action"
    :read-only false
    :doc "A person corrects a pending proposal: declares the corrected (r a b) (r a declared relation) as accept-proposal would, written as ^{:by author :at <now> :reason reason} form, and appends the event :replaced with :replacement, the id of the new proposition. Fails with action/unknown-proposal, action/no-reason, action/bad-result (undeclared relation), action/bad-contribution or the declare-add! errors. Returns the declare-add! answer plus :replaced, :replacement and :by."
    :example "(replace-proposal (:id (first (proposals))) {:r \"revisar\" :a 'Decision :b \"el resumen\"} \"era el resumen\")"}
   {:name "contribute!"
    :signature "(contribute! {:r :a :b :by \"<model> <version>\" :why s :probability p}) | (contribute! contribution {:to file})"
    :category "action"
    :read-only false
    :doc "A model's contribution enters through the policy: the one hook declared with {:on #{:contribution} :effect :decide :scope :calculate :run (fn [ctx] {:decision :accept|:propose|:discard :reason s})} gets {:event :contribution :subject contribution :db-summary} (its :when, Datalog, may take the contribution as ?subject). No policy, or a :when that answers nothing or fails: :propose. :accept declares (r a b) into :to (default kimun/contributions.clj) as ^{:by <model> :at <now> :reason why :probability p} form, through the before-write hooks; :propose leaves it pending; :discard keeps it out of the graph. Every decision is an event of kimun/contributions.edn (:auto-accepted, :proposed, :auto-discarded) with :decided-by \"hook <name> (declared by <author>)\". :by is \"<model> <version>\" (a space), :why non-blank, :probability optional in [0, 1]; else action/bad-contribution with :field; a relation that is not declared is action/bad-result; two :decide hooks are action/ambiguous-policy when the session loads. Returns {:id :decision :reason :decided-by}."
    :example "(contribute! {:r \"revisar\" :a 'Decision :b \"el texto\" :by \"jev 0.3\" :why \"su ancla cambio\" :probability 0.72})"}
   {:name "contribution-log"
    :signature "(contribution-log) | (contribution-log {:by \"<model> <version>\"})"
    :category "action"
    :read-only true
    :doc "The events of kimun/contributions.edn in order, the learning data: [{:event :proposed|:auto-accepted|:auto-discarded|:accepted|:dismissed|:replaced :id :r :a :b :context :by :why :probability :author-kind :at :decided-by :reason :replacement}] without nil keys. With :by, the events of that author plus the decisions of a person about what it proposed."
    :example "(contribution-log {:by \"jev 0.3\"})"}
   {:name "ask-contributor!"
    :signature "(ask-contributor! name {:task :choice|:noul|:score :question s :options [...] :state {...}})"
    :category "action"
    :read-only false
    :doc "Ask the contributor registered under name (a kimun.kernel.ports.contributor/Contributor; today only the fixed kimun.ops.contrib/stub-contributor, no real model) and pass each contribution it answers through contribute!. Returns the contribute! answers in order. Fails with action/unknown-contributor, action/bad-request or action/bad-contributor."
    :example "(ask-contributor! \"stub\" {:task :noul :question \"¿revisar Decision?\"})"}
   {:name "reload!"
    :signature "(reload!)"
    :category "meta"
    :read-only false
    :doc "Reload all kimun/*.clj declarations and (reading ...) assertions from disk into the live session."
    :example "(reload!)"}
   {:name "projection-rules"
    :signature "(projection-rules name)"
    :category "models"
    :read-only true
    :doc "Inspect the fields, SHACL facets, target class, and template rules derived from `(def-projection name ...)`."
    :example "(projection-rules \"TaskDoc\")"}
   {:name "projection-report"
    :signature "(projection-report) | (projection-report name)"
    :category "models"
    :read-only true
    :doc "Report ingested projection files, unreadable documents, SHACL shape violations, and round-trip loss summaries."
    :example "(projection-report)"}
   {:name "write-projection!"
    :signature "(write-projection! path fields) | (write-projection! path fields {:expected-hash h :base text :projection name})"
    :category "models"
    :read-only false
    :doc "Validate, merge with existing document fields, render deterministically, check :before-write hooks and optimistic lock/3-way merge, write `path`, and reload the live session."
    :example "(write-projection! \"notes/a.md\" {:status \"active\"})"}
   {:name "pkg-new!"
    :signature "(pkg-new! {:ring <1|2|3|4> :id pkg/name})"
    :category "packages"
    :read-only false
    :doc "Generate a per-ring package skeleton (pkg.edn, starter source, contract tests) under kimun/packages/ and verify with pkg-check."
    :example "(pkg-new! {:ring 3 :id 'demo/views})"}
   {:name "author-structural-edit!"
    :signature "(author-structural-edit! rel-path op opts)"
    :category "authoring"
    :read-only false
    :doc "Apply a structural block operation (:move, :wrap, :unwrap, :extract) on `rel-path` respecting `:expected-hash` / `:base`, before-write hooks, and atomic save."
    :example "(author-structural-edit! \"docs/a.md\" :move {:from-idx 1 :to-idx 0 :expected-hash h})"}
   {:name "propagation-plan"
    :signature "(propagation-plan edited-path) | (propagation-plan edited-path before-rows)"
    :category "support"
    :read-only true
    :doc "Compute anchor degradations, Sostén downstream consequences, and non-destructive `:correction-proposal` entries after editing `edited-path`."
    :example "(propagation-plan \"docs/spec.md\")"}
   {:name "reversibility"
    :signature "(reversibility preview-entry)"
    :category "generate"
    :read-only true
    :doc "Check whether a `(preview)` entry satisfies the reversible-projection subset (all blocks carrying distinct `:resolved` `:origin` refs and `:lost = 0`)."
    :example "(reversibility (first (preview)))"}
   {:name "writeback-plan"
    :signature "(writeback-plan preview-entry edited-blocks)"
    :category "generate"
    :read-only true
    :doc "Purely map edited blocks of a reversible `preview` entry back to source line patches, or return `{:ok? false :uninvertible [...]}` without touching disk."
    :example "(writeback-plan (first (preview)) [{:id \"b-0\" :text \"updated\"}])"}
   {:name "diagram-amend-form"
    :signature "(diagram-amend-form prop action args)"
    :category "views"
    :read-only true
    :doc "Build an append-only declarative amendment (`:redirect`, `:retype`, `:rename`) with `:replaces` and `:reason` without rewriting history. There is no `:retract`: to take a proposition out, remove the form that declares it (`kimun declare remove --to FILE 'FORM'`); any other action is amend/unknown-action."
    :example "(diagram-amend-form prop :retype {:relation \"refines\" :reason \"more specific\"})"}])
