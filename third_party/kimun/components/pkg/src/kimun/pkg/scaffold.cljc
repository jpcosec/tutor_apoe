(ns kimun.pkg.scaffold
  "Pure per-ring package scaffold generator (`kimun pkg new --ring <1|2|3|4> <id>`),
   emitting `pkg.edn` with valid `:sha256`, Ring-specific starter source file(s),
   and minimal executable contract tests using `kimun.lib.pkg.contracts`."
  (:require [clojure.edn :as edn]
            [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.pkg.manifest :as manifest]))

(defn- normalize-pkg-id
  "Validates qualified package symbol `id` (`ns/name`) and returns `{:id :ns-str :name-str :slug}`."
  [raw-id]
  (let [sym (cond
              (symbol? raw-id) raw-id
              (string? raw-id) (when (not (str/blank? raw-id)) (symbol (str/trim raw-id)))
              :else nil)]
    (when-not (and (symbol? sym)
                   (some? (namespace sym))
                   (not (str/blank? (name sym)))
                   (re-matches #"^[a-z][a-z0-9-]*$" (namespace sym))
                   (re-matches #"^[a-z][a-z0-9-]*$" (name sym)))
      (err/raise :pkg/invalid-id
                 (str "package id must be a lowercase qualified symbol `pkg/name`, got " (pr-str raw-id))
                 {:id (pr-str raw-id)}))
    (let [ns-part (namespace sym)
          nm-part (name sym)
          clj-ns (str (str/replace ns-part "-" "_") "." (str/replace nm-part "-" "_"))]
      {:id sym
       :ns-part ns-part
       :name-part nm-part
       :clj-ns clj-ns
       :file-stem (str (str/replace ns-part "-" "_") "/" (str/replace nm-part "-" "_"))})))

(defn- ring1-sources
  "Builds starter ontology source + contract test for Ring 1."
  [{:keys [id ns-part name-part iri prefix clj-ns entry-path test-path]}]
  (let [vocab-ns (str ns-part "." name-part)
        entry-src (str "(ns " vocab-ns "\n"
                       "  \"Ring 1 ontology package " id ".\"\n"
                       "  {:iri " (pr-str iri) " :how :declared :by " (pr-str ns-part) "}\n"
                       "  (:require [vocab.rdf :as rdf]\n"
                       "            [vocab.rdfs :as rdfs]\n"
                       "            [vocab.dcterms :as dcterms]))\n\n"
                       "(relation item-note \"Domain note attached to item A.\" {:kind :datatype})\n\n"
                       "(rdf/type " vocab-ns "/Item rdfs/Class)\n")
        sha (manifest/sha256-str entry-src)
        manifest-map {:id id
                      :ring 1
                      :version "0.1.0"
                      :default-prefix prefix
                      :iri iri
                      :requires {'vocab/dcterms "1.0.0"}
                      :provides {:ontologies [id]}
                      :entry entry-path
                      :sha256 sha}
        test-src (str "(ns " clj-ns "-test\n"
                      "  \"Contract test for Ring 1 package " id ".\"\n"
                      "  (:require [clojure.edn :as edn]\n"
                      "            [clojure.test :refer [deftest is]]\n"
                      "            [kimun.pkg.interface.contracts :as contracts]))\n\n"
                      "(deftest ring-1-contract-test\n"
                      "  (let [manifest (edn/read-string " (pr-str (pr-str manifest-map)) ")\n"
                      "        res (contracts/verify-ring1-package\n"
                      "             {:manifest manifest\n"
                      "              :sources [{:file " (pr-str entry-path) "\n"
                      "                         :text " (pr-str entry-src) "}]})]\n"
                      "    (is (true? (:ok res)) (pr-str (:findings res)))))\n")]
    {:manifest manifest-map
     :files {"pkg.edn" (str (pr-str manifest-map) "\n")
             entry-path entry-src
             test-path test-src}}))

(defn- ring2-sources
  "Builds starter derived-engine source + rebuild-from-db test for Ring 2."
  [{:keys [id clj-ns entry-path test-path]}]
  (let [entry-src (str "(ns " clj-ns "\n"
                       "  \"Ring 2 derived engine package " id " following `contracts/DerivedEngine`.\"\n"
                       "  (:require [kimun.pkg.interface.contracts :as contracts]))\n\n"
                       "(defn create-engine\n"
                       "  \"Instantiates a disposable Ring 2 `DerivedEngine` backed by Datalog.\"\n"
                       "  []\n"
                       "  (contracts/make-datalog-engine))\n")
        sha (manifest/sha256-str entry-src)
        manifest-map {:id id
                      :ring 2
                      :version "0.1.0"
                      :requires {'vocab/dcterms "1.0.0"}
                      :provides {:engines [id]}
                      :entry entry-path
                      :sha256 sha}
        test-src (str "(ns " clj-ns "-test\n"
                      "  \"Rebuild-from-db contract test for Ring 2 package " id ".\"\n"
                      "  (:require [clojure.test :refer [deftest is]]\n"
                      "            [kimun.graph.interface.db :as db]\n"
                      "            [kimun.ports.interface.default :as host]\n"
                      "            [kimun.pkg.interface.contracts :as contracts]\n"
                      "            [" clj-ns " :as eng]))\n\n"
                      "(deftest ring-2-contract-test\n"
                      "  (let [d (-> (db/empty-db)\n"
                      "              (db/transact host/host\n"
                      "                           [{:op :def-relation :relation \"r\" :context \"app\" :doc \"rel\" :at nil}\n"
                      "                            {:op :assert :r \"app/r\" :a {:term \"app/A\"} :b {:term \"app/B\"}\n"
                      "                             :context \"app\" :how :declared :at nil}]))\n"
                      "        res (contracts/verify-ring2-engine (eng/create-engine) d '[:find [?b ...] :where [?p :prop/r \"app/r\"] [?p :prop/b-id ?b]])]\n"
                      "    (is (true? (:ok res)) (pr-str (:findings res)))))\n")]
    {:manifest manifest-map
     :files {"pkg.edn" (str (pr-str manifest-map) "\n")
             entry-path entry-src
             test-path test-src}}))

(defn- ring3-sources
  "Builds starter Ring 3 projection source + uniform envelope/roundtrip test for Ring 3."
  [{:keys [id clj-ns entry-path test-path]}]
  (let [entry-src (str "(ns " clj-ns "\n"
                       "  \"Ring 3 domain projection package " id " emitting `{:data :projection :lost :looked :empty-reason}`.\"\n"
                       "  (:require [kimun.pkg.interface.contracts :as contracts]))\n\n"
                       "(defn project\n"
                       "  \"Projects propositions of canonical `db` under the uniform Ring 3 envelope.\"\n"
                       "  [db _opts]\n"
                       "  (let [items (->> (:propositions db)\n"
                       "                   (map (fn [p] {:r (:r p) :a (:a p) :b (:b p)}))\n"
                       "                   (sort-by (comp pr-str (juxt :r :a :b)))\n"
                       "                   vec)]\n"
                       "    (contracts/ring3-envelope\n"
                       "     {:data (when (seq items) items)\n"
                       "      :projection {:id '" id "\n"
                       "                   :rules \"sorted (R A B) triple projection\"\n"
                       "                   :conserves :part\n"
                       "                   :check :roundtrip\n"
                       "                   :lost [:provenance-ids :lines]}\n"
                       "      :lost [:provenance-ids :lines]\n"
                       "      :looked {:propositions (count items)}\n"
                       "      :empty-reason (when (empty? items) \"grafo-vacio\")})))\n\n"
                       "(def descriptor\n"
                       "  \"Ring 3 executable projection descriptor.\"\n"
                       "  {:id '" id "\n"
                       "   :requires-ontologies []\n"
                       "   :rules \"sorted (R A B) triple projection\"\n"
                       "   :keeps [:r :a :b]\n"
                       "   :project project\n"
                       "   :read-back (fn [_db out _opts] (set (map (juxt :r :a :b) (:data out))))\n"
                       "   :check-roundtrip (fn [db out opts]\n"
                       "                      {:ok (= (:data out) (:data (project db opts)))\n"
                       "                       :lost (:lost out)})})\n")
        sha (manifest/sha256-str entry-src)
        manifest-map {:id id
                      :ring 3
                      :version "0.1.0"
                      :requires {'vocab/dcterms "1.0.0"}
                      :provides {:projections [id]}
                      :entry entry-path
                      :sha256 sha}
        test-src (str "(ns " clj-ns "-test\n"
                      "  \"Uniform contract test for Ring 3 package " id ".\"\n"
                      "  (:require [clojure.test :refer [deftest is]]\n"
                      "            [kimun.graph.interface.db :as db]\n"
                      "            [kimun.ports.interface.default :as host]\n"
                      "            [kimun.pkg.interface.contracts :as contracts]\n"
                      "            [" clj-ns " :as proj]))\n\n"
                      "(deftest ring-3-contract-test\n"
                      "  (let [d (-> (db/empty-db)\n"
                      "              (db/transact host/host\n"
                      "                           [{:op :def-relation :relation \"r\" :context \"app\" :doc \"rel\" :at nil}\n"
                      "                            {:op :assert :r \"app/r\" :a {:term \"app/A\"} :b \"ok\" :context \"app\" :how :declared :at nil}]))\n"
                      "        res (contracts/verify-ring3-projection proj/descriptor d (db/empty-db) {})]\n"
                      "    (is (true? (:ok res)) (pr-str (:findings res)))))\n")]
    {:manifest manifest-map
     :files {"pkg.edn" (str (pr-str manifest-map) "\n")
             entry-path entry-src
             test-path test-src}}))

(defn- ring4-sources
  "Builds starter Ring 4 face/quarantine command source + envelope test for Ring 4."
  [{:keys [id clj-ns entry-path test-path quarantine? retire-when]}]
  (let [entry-src (str "(ns " clj-ns "\n"
                       "  \"Ring 4 face/quarantine package " id " returning `kimun.ops.envelope` values.\"\n"
                       "  (:require [kimun.ops.interface.envelope :as envelope]))\n\n"
                       "(defn run-command\n"
                       "  \"Executes Ring 4 command returning an `ops.envelope` map.\"\n"
                       "  [{:keys [fail?]}]\n"
                       "  (if fail?\n"
                       "    (envelope/failure :pkg/bad-input \"rejected invalid input\" {:pkg " (pr-str (str id)) "} 2)\n"
                       "    (envelope/ok " (pr-str (str id)) " {:data {:status \"ok\"}})))\n")
        sha (manifest/sha256-str entry-src)
        manifest-map (cond-> {:id id
                              :ring 4
                              :version "0.1.0"
                              :requires {'vocab/dcterms "1.0.0"}
                              :provides {:faces [id]}
                              :entry entry-path
                              :sha256 sha}
                       quarantine? (assoc :quarantine? true :retire-when retire-when))
        test-src (str "(ns " clj-ns "-test\n"
                      "  \"Envelope and quarantine contract test for Ring 4 package " id ".\"\n"
                      "  (:require [clojure.edn :as edn]\n"
                      "            [clojure.test :refer [deftest is]]\n"
                      "            [kimun.pkg.interface.contracts :as contracts]\n"
                      "            [" clj-ns " :as face]))\n\n"
                      "(deftest ring-4-contract-test\n"
                      "  (let [manifest (edn/read-string " (pr-str (pr-str manifest-map)) ")\n"
                      "        res (contracts/verify-ring4-face\n"
                      "             {:manifest manifest\n"
                      "              :ok-response (face/run-command {:fail? false})\n"
                      "              :error-response (face/run-command {:fail? true})})]\n"
                      "    (is (true? (:ok res)) (pr-str (:findings res)))))\n")]
    {:manifest manifest-map
     :files {"pkg.edn" (str (pr-str manifest-map) "\n")
             entry-path entry-src
             test-path test-src}}))

(defn scaffold-files
  "Generates the pure package file map `{rel-path content}` and parsed `:manifest`
   for `opts` (`:ring`, `:id`, optional `:prefix`, `:iri`, `:quarantine?`, `:retire-when`).
   Raises `:pkg/ring-zero-closed`, `:pkg/invalid-ring`, `:pkg/invalid-id`, or `:pkg/*`
   on invalid manifest options."
  [{:keys [ring id prefix iri quarantine? retire-when]}]
  (let [r (cond
            (integer? ring) (long ring)
            (string? ring) (try (Long/parseLong (str/trim ring)) (catch Exception _ nil))
            :else nil)]
    (when (= 0 r)
      (err/raise :pkg/ring-zero-closed "Ring 0 (canonical kernel) is closed to packages" {:ring 0}))
    (when-not (contains? manifest/valid-rings r)
      (err/raise :pkg/invalid-ring (str ":ring must be 1, 2, 3, or 4; got " (pr-str ring)) {:ring ring}))
    (when (and quarantine? (not= 4 r))
      (err/raise :pkg/quarantine-outside-ring-4
                 (str "`:quarantine? true` is only permitted in Ring 4, got Ring " r)
                 {:ring r}))
    (let [{:keys [id ns-part name-part clj-ns file-stem]} (normalize-pkg-id id)
          pfx (or prefix ns-part)
          eff-iri (or iri (str "urn:kimun:pkg:" ns-part ":" name-part ":"))
          ext (if (= 1 r) ".clj" ".cljc")
          entry-path (str "src/" file-stem ext)
          test-path (str "test/" file-stem "_test.cljc")
          built (case r
                  1 (ring1-sources {:id id :ns-part ns-part :name-part name-part
                                    :iri eff-iri :prefix pfx :clj-ns clj-ns
                                    :entry-path entry-path :test-path test-path})
                  2 (ring2-sources {:id id :clj-ns clj-ns
                                    :entry-path entry-path :test-path test-path})
                  3 (ring3-sources {:id id :clj-ns clj-ns
                                    :entry-path entry-path :test-path test-path})
                  4 (ring4-sources {:id id :clj-ns clj-ns
                                    :entry-path entry-path :test-path test-path
                                    :quarantine? (boolean quarantine?)
                                    :retire-when retire-when}))
          findings (manifest/validate-manifest (:manifest built))]
      (when (seq findings)
        (let [first-f (first findings)]
          (err/raise (:code first-f) (:message first-f) {:findings findings})))
      (assoc built :ring r :id id :entry entry-path :test test-path))))

(defn- pascal-case
  "Converts hyphen/underscore slug `s` into a Lean-safe PascalCase identifier."
  [s]
  (->> (str/split (str s) #"[-_]+")
       (remove str/blank?)
       (map str/capitalize)
       (apply str)))

(defn- plugin-refresh-script
  "Generic Python helper that recomputes `:sha256` inside each `pkg.edn` in-place
   while preserving `:governance` and all other manifest fields."
  []
  (str "\"\"\"Stamp exact `:sha256` hashes into `packages/**/pkg.edn` manifests in-place.\"\"\"\n\n"
       "from __future__ import annotations\n\n"
       "import hashlib\n"
       "import re\n"
       "from pathlib import Path\n\n"
       "ROOT = Path(__file__).resolve().parents[1]\n\n\n"
       "def sha256(path: Path) -> str:\n"
       "    \"\"\"Return lowercase hex SHA-256 digest of file `path`.\"\"\"\n"
       "    return hashlib.sha256(path.read_bytes()).hexdigest()\n\n\n"
       "def main() -> None:\n"
       "    \"\"\"Update `:sha256` in each `pkg.edn` under `packages/` preserving all other fields.\"\"\"\n"
       "    for pkg_edn in sorted((ROOT / \"packages\").rglob(\"pkg.edn\")):\n"
       "        text = pkg_edn.read_text(encoding=\"utf-8\")\n"
       "        m_entry = re.search(r':entry\\s+\"([^\"]+)\"', text)\n"
       "        if not m_entry:\n"
       "            continue\n"
       "        entry_file = pkg_edn.parent / m_entry.group(1)\n"
       "        if not entry_file.is_file():\n"
       "            continue\n"
       "        digest = sha256(entry_file)\n"
       "        new_text = re.sub(r'(:sha256\\s+\")[0-9a-f]{64}(\")', rf'\\\\g<1>{digest}\\\\g<2>', text)\n"
       "        if new_text != text:\n"
       "            pkg_edn.write_text(new_text, encoding=\"utf-8\")\n\n\n"
       "if __name__ == \"__main__\":\n"
       "    main()\n"))

(defn- plugin-precommit-script
  "Git pre-commit hook script enforcing `kimun pkg check --lean`."
  []
  (str "#!/usr/bin/env bash\n"
       "set -euo pipefail\n"
       "ROOT=\"$(git rev-parse --show-toplevel)\"\n"
       "KIMUN_BIN=\"${KIMUN_BIN:-$(command -v kimun || echo \"$HOME/.local/bin/kimun\")}\"\n"
       "if [ ! -x \"$KIMUN_BIN\" ]; then\n"
       "  echo \"kimun binary not found\" >&2\n"
       "  exit 1\n"
       "fi\n"
       "cd \"$ROOT\"\n"
       "KIMUN_NO_RESIDENT=1 \"$KIMUN_BIN\" pkg check --lean >/dev/null\n"))

(defn- plugin-ci-workflow
  "GitHub Actions CI workflow verifying manifests, architectural lints, Lean 4, and tests."
  [kind lean?]
  (str "name: ci\n"
       "on:\n"
       "  push:\n"
       "    branches: [main]\n"
       "  pull_request:\n"
       "jobs:\n"
       (when lean?
         (str "  lean:\n"
              "    runs-on: ubuntu-latest\n"
              "    steps:\n"
              "      - uses: actions/checkout@v4\n"
              "      - uses: leanprover/lean-action@v1\n"
              "        with:\n"
              "          lake-package-directory: formal/lean\n"))
       "  verify:\n"
       "    runs-on: ubuntu-latest\n"
       "    steps:\n"
       "      - uses: actions/checkout@v4\n"
       (if (= :ui kind)
         (str "      - uses: actions/setup-node@v4\n"
              "        with:\n"
              "          node-version: \"22\"\n"
              "      - run: npm ci\n"
              "      - run: npm run typecheck\n"
              "      - run: npm test\n"
              "      - run: npm run build\n")
         (str "      - uses: actions/setup-python@v5\n"
              "        with:\n"
              "          python-version: \"3.12\"\n"
              "      - run: python3 scripts/refresh_manifests.py && git diff --exit-code packages\n"
              "      - run: pip install pytest && pytest -q\n"))))

(defn- plugin-lean-files
  "Generates standalone Lean 4 toolchain, lakefile, root lib, and Invariants module."
  [slug pascal]
  {"formal/lean/lean-toolchain" "leanprover/lean4:v4.36.0\n"
   "formal/lean/lakefile.toml" (str "name = " (pr-str slug) "\n"
                                    "version = \"0.1.0\"\n"
                                    "defaultTargets = [" (pr-str pascal) "]\n\n"
                                    "[[lean_lib]]\n"
                                    "name = " (pr-str pascal) "\n")
   (str "formal/lean/" pascal ".lean") (str "import " pascal ".Invariants\n")
   (str "formal/lean/" pascal "/Invariants.lean")
   (str "/-\n"
        "  Formal state-machine invariants for plugin " slug ".\n"
        "-/\n"
        "namespace " pascal ".Invariants\n\n"
        "inductive Phase where\n"
        "  | draft\n"
        "  | ready\n"
        "  | retired\n"
        "  deriving Repr, BEq, DecidableEq\n\n"
        "def allowedTransition : Phase → Phase → Bool\n"
        "  | .draft, .ready => true\n"
        "  | .ready, .retired => true\n"
        "  | _, _ => false\n\n"
        "theorem retired_is_terminal (p : Phase) :\n"
        "    allowedTransition .retired p = false := by\n"
        "  cases p <;> rfl\n\n"
        "end " pascal ".Invariants\n")})

(defn scaffold-plugin-repo
  "Generates a governed standalone Kimun plugin repository skeleton (`:clj` or `:ui`)
   under `opts` `{:name :kind :lean?}` with per-ring `:governance` lints, optional Lean 4
   proofs, `kimun.lock.edn`, CI workflow, `pre-commit.sh`, and `AGENTS.md`."
  [{plugin-name :name :keys [kind lean?] :or {kind :clj lean? true}}]
  (let [raw-name (some-> plugin-name str str/trim)
        _ (when-not (and raw-name (re-matches #"^[a-z][a-z0-9-]*$" raw-name))
            (err/raise :pkg/invalid-id
                       (str "plugin repo name must match ^[a-z][a-z0-9-]*$, got " (pr-str plugin-name))
                       {:name plugin-name}))
        k (cond
            (contains? #{:clj :ui} kind) kind
            (contains? #{"clj" "ui"} kind) (keyword kind)
            :else (err/raise :pkg/invalid-arg
                             (str "plugin repo :kind must be :clj or :ui, got " (pr-str kind))
                             {:kind kind}))
        clj-pkg (str/replace raw-name "-" "_")
        pascal (pascal-case raw-name)
        lean-mod (str pascal "/Invariants.lean")
        lean-cfg {:required? true :project "formal/lean" :modules [lean-mod]}
        base-lint {:rings? true :docstrings? true}
        files
        (if (= :ui k)
          (let [ui-src (str "(ns " clj-pkg ".ui\n"
                            "  \"Ring 4 governed UI plugin manifest for " raw-name ".\"\n"
                            "  {:iri \"urn:kimun:pkg:" raw-name ":ui:\" :how :declared :by \"" raw-name "\"}\n"
                            "  (:require [vocab.rdf :as rdf]))\n\n"
                            "(def-plugin " raw-name "\n"
                            "  {:doc \"Governed UI contract plugin for " raw-name ".\"})\n\n"
                            "(def-command " raw-name " info\n"
                            "  {:doc \"Describe mounted editor faces and endpoints.\"\n"
                            "   :read-only true\n"
                            "   :mcp {:properties {} :required []}}\n"
                            "  (fn [_args _opts _ctx]\n"
                            "    {:plugin \"" raw-name "\" :contract \"editor-contract-v1\"}))\n")
                ui-gov (cond-> {:lint (assoc base-lint
                                             :scan-paths ["src"]
                                             :forbid-patterns ["prosemirror"
                                                               "from 'htm'"
                                                               "notationId\\s*==="])}
                         lean? (assoc :lean lean-cfg))
                ui-manifest {:id (symbol raw-name "ui")
                             :ring 4
                             :version "0.1.0"
                             :requires {'vocab/rdf "1.0.0"}
                             :provides {:faces [(symbol raw-name "editor-contract")]
                                        :commands [(symbol raw-name "info")]}
                             :governance ui-gov
                             :entry (str "src/" clj-pkg "/ui.clj")
                             :sha256 (manifest/sha256-str ui-src)}]
            {(str "packages/" raw-name "/ui/pkg.edn") (str (pr-str ui-manifest) "\n")
             (str "packages/" raw-name "/ui/src/" clj-pkg "/ui.clj") ui-src
             "kimun.lock.edn" (str "[{:id " raw-name "/ui :path \"packages/" raw-name "/ui\"}]\n")
             "src/index.ts" (str "// Data-driven Editor Contract entry point for " raw-name ".\n"
                                 "export const PLUGIN_ID = '" raw-name "' as const\n")})
          (let [onto-src (str "(ns " clj-pkg ".onto\n"
                              "  \"Ring 1 ontology classes and relations for " raw-name ".\"\n"
                              "  {:iri \"urn:kimun:pkg:" raw-name ":onto:\" :how :declared :by \"" raw-name "\"}\n"
                              "  (:require [vocab.rdf :as rdf]\n"
                              "            [vocab.rdfs :as rdfs]))\n\n"
                              "(def-relation item-state \"Lifecycle state of domain item A.\" {:kind :property})\n\n"
                              "(rdf/type Item rdfs/Class)\n")
                readers-src (str "(ns " clj-pkg ".readers\n"
                                 "  \"Ring 3 readers and projections for " raw-name ".\"\n"
                                 "  {:iri \"urn:kimun:pkg:" raw-name ":readers:\" :how :declared :by \"" raw-name "\"}\n"
                                 "  (:require [" clj-pkg ".onto :as onto]\n"
                                 "            [vocab.rdf :as rdf]))\n\n"
                                 "(def-view items\n"
                                 "  \"Items typed under `" clj-pkg ".onto/Item`.\"\n"
                                 "  {:query \"[:find ?x :where [?p :prop/r \\\"vocab.rdf/type\\\"] [?p :prop/a ?r] [?r :term/name ?x]]\"})\n")
                cli-src (str "(ns " clj-pkg ".cli\n"
                             "  \"Ring 4 governed CLI and MCP commands for " raw-name ".\"\n"
                             "  {:iri \"urn:kimun:pkg:" raw-name ":cli:\" :how :declared :by \"" raw-name "\"}\n"
                             "  (:require [" clj-pkg ".onto :as onto]))\n\n"
                             "(def-plugin " raw-name "\n"
                             "  {:doc \"Governed plugin commands for " raw-name ".\"})\n\n"
                             "(def-command " raw-name " status\n"
                             "  {:doc \"Summarize loaded domain facts.\"\n"
                             "   :read-only true\n"
                             "   :mcp {:properties {} :required []}}\n"
                             "  (fn [_args _opts _ctx]\n"
                             "    {:plugin \"" raw-name "\" :summary (summary)}))\n")
                onto-manifest (cond-> {:id (symbol raw-name "onto")
                                       :ring 1
                                       :version "0.1.0"
                                       :default-prefix raw-name
                                       :iri (str "urn:kimun:pkg:" raw-name ":onto:")
                                       :requires {'vocab/rdf "1.0.0" 'vocab/rdfs "1.0.0"}
                                       :provides {:ontologies [(symbol (str clj-pkg ".onto"))]}
                                       :governance (cond-> {:lint base-lint}
                                                     lean? (assoc :lean lean-cfg))
                                       :entry (str "src/" clj-pkg "/onto.clj")
                                       :sha256 (manifest/sha256-str onto-src)})
                readers-manifest {:id (symbol raw-name "readers")
                                  :ring 3
                                  :version "0.1.0"
                                  :requires {(symbol raw-name "onto") "0.1.0" 'vocab/rdf "1.0.0"}
                                  :provides {:views [(symbol raw-name "items")]}
                                  :governance {:lint base-lint}
                                  :entry (str "src/" clj-pkg "/readers.clj")
                                  :sha256 (manifest/sha256-str readers-src)}
                cli-manifest {:id (symbol raw-name "cli")
                              :ring 4
                              :version "0.1.0"
                              :requires {(symbol raw-name "onto") "0.1.0"
                                         (symbol raw-name "readers") "0.1.0"}
                              :provides {:commands [(symbol raw-name "status")]}
                              :governance {:lint base-lint}
                              :entry (str "src/" clj-pkg "/cli.clj")
                              :sha256 (manifest/sha256-str cli-src)}
                test-py (str "\"\"\"End-to-end verification test for `kimun-plugin-" raw-name "`.\"\"\"\n\n"
                             "from __future__ import annotations\n\n"
                             "import json\n"
                             "import os\n"
                             "import shutil\n"
                             "import subprocess\n"
                             "from pathlib import Path\n\n"
                             "REPO_ROOT = Path(__file__).resolve().parents[1]\n\n\n"
                             "def test_governance_and_cli() -> None:\n"
                             "    kimun = str(Path.home() / '.local' / 'bin' / 'kimun') if (Path.home() / '.local' / 'bin' / 'kimun').is_file() else shutil.which('kimun')\n"
                             "    assert kimun is not None\n"
                             "    chk = subprocess.run([kimun, 'pkg', 'check', '--lean'], cwd=str(REPO_ROOT), env={**os.environ, 'KIMUN_NO_RESIDENT': '1'}, capture_output=True, text=True)\n"
                             "    assert chk.returncode == 0, chk.stdout + chk.stderr\n"
                             "    st = subprocess.run([kimun, '" raw-name "', 'status', '--memory'], cwd=str(REPO_ROOT), env={**os.environ, 'KIMUN_NO_RESIDENT': '1'}, capture_output=True, text=True)\n"
                             "    assert st.returncode == 0, st.stdout + st.stderr\n"
                             "    assert json.loads(st.stdout)['ok'] is True\n")]
            {(str "packages/" raw-name "/onto/pkg.edn") (str (pr-str onto-manifest) "\n")
             (str "packages/" raw-name "/onto/src/" clj-pkg "/onto.clj") onto-src
             (str "packages/" raw-name "/readers/pkg.edn") (str (pr-str readers-manifest) "\n")
             (str "packages/" raw-name "/readers/src/" clj-pkg "/readers.clj") readers-src
             (str "packages/" raw-name "/cli/pkg.edn") (str (pr-str cli-manifest) "\n")
             (str "packages/" raw-name "/cli/src/" clj-pkg "/cli.clj") cli-src
             "kimun.lock.edn" (str "[\n"
                                   "  {:id " raw-name "/onto :path \"packages/" raw-name "/onto\"}\n"
                                   "  {:id " raw-name "/readers :path \"packages/" raw-name "/readers\"}\n"
                                   "  {:id " raw-name "/cli :path \"packages/" raw-name "/cli\"}\n"
                                   "]\n")
             "tests/test_plugin.py" test-py}))
        common-files
        (merge
         {".gitignore" ".lake/\nnode_modules/\ndist/\n__pycache__/\n.pytest_cache/\n*.pyc\n.kimun/\n"
          "README.md" (str "# kimun-plugin-" raw-name "\n\n"
                           "Standalone governed Kimun plugin (`" (name k) "`).\n\n"
                           "## Governance\n\n"
                           "```bash\n"
                           "KIMUN_NO_RESIDENT=1 kimun pkg check --lean\n"
                           "python3 scripts/refresh_manifests.py\n"
                           "```\n")
          "AGENTS.md" (str "# Repository Guidelines\n\n"
                           "## Architecture & Rings\n\n"
                           "- Respect Ring 1 (ontologies/shapes) -> Ring 3 (readers/views) -> Ring 4 (CLI/UI) monotonicity.\n"
                           "- Keep `:governance` active in `pkg.edn` (`:lint` + " (if lean? "Lean 4 proofs under `formal/lean/`" "lint rules") ").\n"
                           "- After editing `.clj` entries, run `python3 scripts/refresh_manifests.py` to update `:sha256`.\n\n"
                           "## Verification\n\n"
                           "- Run `KIMUN_NO_RESIDENT=1 kimun pkg check --lean` before committing.\n")
          "scripts/refresh_manifests.py" (plugin-refresh-script)
          "scripts/pre-commit.sh" (plugin-precommit-script)
          ".github/workflows/ci.yml" (plugin-ci-workflow k lean?)}
         (when lean?
           (plugin-lean-files raw-name pascal)))]
    {:name raw-name
     :kind k
     :lean? (boolean lean?)
     :files (merge files common-files)}))
