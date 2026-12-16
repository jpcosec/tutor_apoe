(ns kimun.ops.doctor
  "Unified project diagnostics (`kimun doctor`): aggregates declarations,
   Sostén anchors/certainty, packages (`pkg check`), git include boundaries
   (`kimun.include.edn`), SHACL shapes, models (projections, universal types,
   SCXML machines), Markdown `[[links]]`, and `(generated ...)` freshness, classifying
   every finding as `:expected`, `:repairable`, or `:error`."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.string :as str]
            [kimun.anchoring.interface.declared :as declared-anchors]
            [kimun.base.interface.err :as err]
            [kimun.ports.interface.default :as host]
            [kimun.ports.interface.git :as git]
            [kimun.support.interface.support :as support]
            [kimun.declare.interface.authoring :as authoring]
            [kimun.declare.interface.declare :as declare]
            [kimun.declare.interface.generate :as generate]
            [kimun.declare.interface.include :as include]
            [kimun.declare.interface.propositions :as props]
            [kimun.languages.interface.languages :as languages]
            [kimun.links.interface.core :as links]
            [kimun.links.interface.recovery :as links-recovery]
            [kimun.pkg.interface.resolver :as resolver]
            [kimun.rdf.interface.shapes :as rdf-shapes]
            [kimun.scxml.interface :as scxml]
            [kimun.session.interface.engine :as engine]
            [kimun.session.interface.session :as session]
            [kimun.typing.interface.typing :as typing]
            [kimun.ops.plugins :as plugins]
            [kimun.ops.sdk :as sdk]
            [kimun.ops.grammar :as grammar]))

(def severities
  "Closed ordered set of diagnostic severity keywords returned by `diagnose`."
  #{:expected :repairable :error})

(defn- name-or-str
  "String name of keyword or non-nil value `v`, including namespace when keyword."
  [v]
  (cond
    (keyword? v) (if-let [ns-p (namespace v)]
                   (str ns-p "/" (name v))
                   (name v))
    (some? v) (str v)
    :else "unknown"))

(defn- git-tracked-files
  "Tracked files relative to `root` when inside a git work tree, else nil."
  [root]
  (let [inside (try
                 (process/shell {:out :string :err :string :continue true :dir (str root)}
                                "git" "rev-parse" "--is-inside-work-tree")
                 (catch Exception _ nil))]
    (when (and inside (zero? (:exit inside)) (= "true" (str/trim (str (:out inside)))))
      (let [r (process/shell {:out :string :err :string :continue true :dir (str root)}
                             "git" "ls-files" "-z")]
        (when (zero? (:exit r))
          (->> (str/split (str (:out r)) #"\u0000")
               (remove str/blank?)
               vec))))))

(defn- workspace-files-for-include
  "Regular files under `root` (excluding `.git` and `.kimun`) for include diffing."
  [root]
  (->> (fs/glob (str root) "**" {:hidden true})
       (remove #(or (fs/directory? %)
                    (re-find #"(^|/)(\.git|\.kimun)(/|$)" (str (fs/relativize root %)))))
       (map #(str/replace (str (fs/relativize root %)) "\\" "/"))
       sort
       vec))

(def ^:private anchor-repair
  "What repairs a `:moved` or `:loose` node: look at what changed, then
   re-anchor it or mark the change as seen."
  "kimun stores changed, then (reanchor! ...) or kimun stores seen --set HEAD")

(defn- check-anchors
  "Sostén anchor findings over the propositions `ps` of the tolerant session,
   measured as `kimun stores health` measures them (`sdk/anchor-standing`, the
   input of `(certainty)`, and the anchor rows of `(anchors)`), without reading
   the declarations again: a node `:moved` or `:loose` is `:repairable`, an
   anchor whose inner locator its language does not support is `:expected`, and
   any other anchor that does not resolve now (missing file, unresolved,
   ambiguous) is an `:error`. An anchor whose proposition another one `:replaces`
   (`reanchor!`, principle 7) no longer supports anything: it stays declared and
   is not a finding. The session keeps no `:replaces`, so `replaced` (the ids
   replaced in the declarations as read, `support/replaced-ids`) says which ones."
  [root ps read-now replaced]
  (let [anchor-ps (filterv (fn [p] (and (not (contains? replaced (:id p)))
                                        (some #(and (map? %) (:anchor %)) [(:a p) (:b p)])))
                           ps)]
    (if (empty? anchor-ps)
      []
      (let [standing (sdk/anchor-standing root anchor-ps)
            cert (support/certainty standing)
            rows (declared-anchors/states host/host anchor-ps
                                          {:read-now read-now :languages languages/default})
            ;; a node can be anchored in several files: name the files of the
            ;; anchors that are not :resolved, the ones that made it :moved/:loose
            path-of (->> standing
                         (filter #(and (:other-ref %) (get-in % [:anchor :path])
                                       (not= :resolved (support/anchor-status (:status %)))))
                         (group-by :other-ref)
                         (into {} (map (fn [[node rs]]
                                         [node (->> rs (map #(get-in % [:anchor :path])) distinct sort
                                                    (str/join ", "))]))))
            cert-findings (for [[node st] (sort-by (comp str key) cert)
                                :when (#{:moved :loose} st)
                                :let [p (get path-of node)]]
                            {:severity :repairable
                             :category :anchors
                             :code (str "anchors/" (name st))
                             :doc p
                             :detail (str "anchor certainty of `" node "` is :" (name st)
                                          (when p (str " (" p ")")))
                             :repair anchor-repair})
            row-findings (keep (fn [row]
                                 (let [st (:status row)
                                       p (get-in row [:anchor :path])]
                                   (cond
                                     (contains? #{:resolved :anchored} st) nil

                                     (= :unsupported st)
                                     {:severity :expected
                                      :category :anchors
                                      :code "anchors/unsupported"
                                      :doc p
                                      :detail (or (:reason row) (:why row)
                                                  (str "inner locator unsupported on `" p "`"))}

                                     :else
                                     {:severity :error
                                      :category :anchors
                                      :code (str "anchors/" (name-or-str st))
                                      :doc p
                                      :detail (or (:why row)
                                                  (str "anchor `" (:ref row) "` is :" (name-or-str st)))})))
                               rows)]
        (vec (concat cert-findings row-findings))))))

(defn- check-shapes
  "SHACL health: `(validate-shapes)` of the live session `sess` when `db`
   declares shapes (`def-type` or `sh:NodeShape`). An `sh:Violation` is an
   `:error`; `sh:Warning` and `sh:Info` are `:expected` (reported, they do not
   block). A project without shapes yields nothing."
  [sess db]
  (if-not (str/includes? (str (rdf-shapes/shapes-graph db {:grammar-db (grammar/grammar-db)})) "NodeShape")
    []
    (try
      (let [{:keys [results]} (:value (session/eval! sess '(validate-shapes)))]
        (mapv (fn [r]
                (let [sev (str (:severity r))]
                  {:severity (if (str/ends-with? sev "Violation") :error :expected)
                   :category :shapes
                   :code (str "shapes/" (last (str/split sev #"[/:#]")))
                   :doc (some-> (:focus r) str)
                   :detail (str (or (:message r) "SHACL validation result")
                                (when (:source-shape r) (str " (" (:source-shape r) ")")))}))
              results))
      (catch Throwable e
        [{:severity :error
          :category :shapes
          :code "shapes/engine-error"
          :doc nil
          :detail (or (ex-message e) (pr-str e))}]))))

(defn- check-packages
  "Evaluates `kimun.lib.pkg.resolver/check-project` findings at `root`."
  [root]
  (let [res (try (resolver/check-project (str root))
                 (catch Throwable e
                   {:findings [{:code :pkg/error :message (ex-message e)}]}))]
    (mapv (fn [f]
            {:severity :error
             :category :packages
             :code (name-or-str (or (:code f) (:type f) "pkg/invalid"))
             :doc (or (:path f) (:manifest-path f))
             :detail (or (:message f) (pr-str f))})
          (:findings res))))

(defn- check-include
  "Evaluates `kimun.include.edn` against git tracked & working tree files."
  [root]
  (let [repo (try (git/repo-root root) (catch Exception _ nil))
        inc-file (fs/path root "kimun.include.edn")]
    (cond
      (nil? repo)
      [{:severity :expected
        :category :include
        :code "include/no-git"
        :doc nil
        :detail "project is not inside a git repository; include boundary skipped"}]

      (not (fs/regular-file? inc-file))
      [{:severity :expected
        :category :include
        :code "include/absent"
        :doc nil
        :detail "no kimun.include.edn at project root"}]

      :else
      (try
        (let [cfg (include/parse (slurp (str inc-file)))
              ws (workspace-files-for-include root)
              tracked (or (git-tracked-files root) [])
              plan (include/plan cfg ws)
              d (include/diff cfg plan {:tracked tracked :files ws :store-documents #{}})
              repair-cmd {"declared-missing" "kimun include check"
                          "declared-not-tracked" "kimun include check --staged"
                          "tracked-undeclared" "kimun include gitignore --write"}]
          (vec (for [[k paths] (:findings d)
                     :when (seq paths)
                     p paths
                     :let [kname (name k)]]
                 {:severity :repairable
                  :category :include
                  :code (str "include/" kname)
                  :doc p
                  :detail (str "include finding " kname ": " p)
                  :repair (get repair-cmd kname "kimun include check")})))
        (catch Throwable e
          [{:severity :error
            :category :include
            :code "include/invalid"
            :doc "kimun.include.edn"
            :detail (or (ex-message e) (pr-str e))}])))))

(defn- check-models
  "Evaluates projection findings, the documents that cannot be written back, universal type
   validation, and SCXML machine checks. A round trip that only loses what the model declares
   (`:losses`, YAML comments and style) is not a finding: it is the model's known loss."
  [db read-now proj-report]
  (let [proj-findings (for [f (:findings proj-report)]
                        {:severity :error
                         :category :models
                         :code (name-or-str (or (:code f) "projection/error"))
                         :doc (:path f)
                         :detail (or (:message f) (pr-str f))})
        roundtrip-findings (for [rt (:roundtrips proj-report)
                                 :when (:error rt)]
                             {:severity :error
                              :category :models
                              :code "models/roundtrip"
                              :doc (:path rt)
                              :detail (str "the document cannot be read and written back under its"
                                           " model: " (:error rt))})
        tres (typing/validate host/host db {:read-now read-now})
        type-findings (for [r (:results tres)
                            :when (not (:valid? r))]
                        {:severity :error
                         :category :models
                         :code "types/invalid"
                         :doc (or (get-in r [:at :file])
                                  (get-in r [:target :path])
                                  (get-in r [:target :anchor :path]))
                         :detail (str "type `" (:type r) "` validation failed: "
                                      (str/join "; " (:errors r)))})
        scxml-findings (for [f (scxml/check-machines db)]
                         {:severity :error
                          :category :models
                          :code (name-or-str (or (:code f) "scxml/invalid"))
                          :doc nil
                          :detail (or (:message f) (pr-str f))})]
    (vec (concat proj-findings roundtrip-findings type-findings scxml-findings))))

(def ^:private history-roots
  "Paths whose Markdown is history, not live documentation: `docs/archive/` (the archived
   v2 drafts and the material kept as reference) and `runs/` (session evidence and
   measurements). A `[[link]]` there points at something that was left behind on purpose,
   so it is not a broken link of the project: on 2026-12-13 doctor reported 138 of them
   here and none of the 5 in `docs/v2/` was actionable the same way."
  ["docs/archive/" "runs/"])

(defn- history?
  "True when `path` is under one of `history-roots`."
  [path]
  (boolean (some #(str/starts-with? (str path) %) history-roots)))

(defn- check-links
  "Finds unresolved `[[links]]` across project Markdown files."
  [read-now repo-paths]
  (let [present (set repo-paths)
        by-stem (group-by links-recovery/stem repo-paths)
        lookup (fn [{:keys [target from]}]
                 (let [base (first (str/split (str target) #"#" 2))
                       near (when from
                              (some-> (fs/parent from) (fs/path base) fs/normalize str
                                      authoring/normalize-rel-path))]
                   (concat (map (fn [p] {:path p :source :store}) (get by-stem base))
                           (for [p (distinct (remove nil? [near (authoring/normalize-rel-path base)]))
                                 :when (contains? present p)]
                             {:path p :source :path}))))]
    (vec (for [f (props/members "**/*.md" repo-paths)
               :when (not (history? f))
               :let [text (read-now f)]
               :when (string? text)
               l (:links (links/recover-links f {:lookup lookup :content #(or (read-now %) "")}))
               :when (not (:resolved l))]
           (cond-> {:severity :error
                    :category :links
                    :code "links/unresolved"
                    :doc f
                    :target (:target l)
                    :reason (some-> (:reason l) name)
                    :detail (str "unresolved link [[" (:target l) "]] in " f
                                 (when-let [r (:reason l)] (str " (" (name r) ")")))}
             (:predicate l) (assoc :predicate (:predicate l)))))))

(defn- check-generated
  "Checks `(generated ...)` recipes for missing or stale generated outputs on disk."
  [root read-now repo-paths]
  (let [sources (plugins/project-sources root)]
    (if (empty? sources)
      []
      (try
        (let [{:keys [results]} (declare/read-project-tolerant host/host sources {})
              recs (declare/recipes results)]
          (if (empty? recs)
            []
            (let [ps (vec (mapcat :propositions results))
                  outs (generate/run host/host recs {:propositions ps :paths repo-paths :read-now read-now} {})]
              (vec (keep (fn [{:keys [path text]}]
                           (let [existing (read-now path)]
                             (when (not= text existing)
                               {:severity :repairable
                                :category :generated
                                :code (if (nil? existing) "generated/missing" "generated/stale")
                                :doc path
                                :detail (str "generated output "
                                             (if (nil? existing) "missing: " "differs on disk: ")
                                             path)
                                :repair "kimun declare generate"})))
                         outs)))))
        (catch Throwable e
          [{:severity :error
            :category :generated
            :code "generated/error"
            :doc nil
            :detail (or (ex-message e) (pr-str e))}])))))

(defn- normalize-only
  "Normalizes optional `:only` filter to a severity keyword or nil."
  [only]
  (when (some? only)
    (let [k (cond (keyword? only) only
                  (string? only) (keyword (str/lower-case (str/trim only)))
                  :else nil)]
      (when-not (contains? severities k)
        (err/raise :cli/usage
                   (str "--only must be one of expected, repairable, error; got " (pr-str only))
                   {:only only}))
      k)))

(defn compact!
  "Compacts `.kimun/datalevin` under project `cwd` via `engine/compact-dir!`."
  [cwd]
  (let [root (plugins/project-root (or cwd "."))
        dtlv-dir (str (fs/path root ".kimun" "datalevin"))]
    (engine/compact-dir! {:dir dtlv-dir})))

(defn diagnose
  "Runs unified diagnostics across project directory `cwd` without mutating disk:
   - `:declarations` (broken `.clj` declaration files & readers)
   - `:anchors` (Sostén anchor resolution & certainty, as `stores health`)
   - `:shapes` (SHACL health, `(validate-shapes)`)
   - `:packages` (`kimun pkg check`)
   - `:include` (`kimun.include.edn` & git tracking boundary)
   - `:models` (projections, universal types, SCXML machines)
   - `:links` (unresolved `[[links]]` in Markdown)
   - `:generated` (stale or missing `(generated ...)` outputs)

   Classifies every finding into `:expected`, `:repairable` (with `:repair` CLI
   hint), or `:error`. Option `:only` filters `:findings` to one severity;
   `:compact` compacts `.kimun/datalevin` atomically into v3 before diagnosing."
  ([cwd] (diagnose cwd {}))
  ([cwd opts]
   (let [only (normalize-only (:only opts))
         root (plugins/project-root (or cwd "."))
         compact-res (when (:compact opts)
                       (engine/compact-dir! {:dir (str (fs/path root ".kimun" "datalevin"))}))
         read-now (plugins/project-reader root)
         repo-paths (plugins/repo-files root)
         info (plugins/open-project-session (str root) {:memory true :read-only true :tolerant? true})]
     (try
       (let [sess (:session info)
             snap (session/snapshot sess)
             db (:db snap)
             proj-report (:projection-report @(:state sess))
             decl-findings (concat
                            (for [e (:declaration-errors snap)]
                              {:severity :error
                               :category :declarations
                               :code (name-or-str (or (:kind e) "declare/error"))
                               :doc (:file e)
                               :detail (or (:message e) (pr-str e))})
                            (for [e (:reading-errors info)]
                              {:severity :error
                               :category :declarations
                               :code (name-or-str (or (:kind e) "reading/error"))
                               :doc (:file e)
                               :detail (or (:message e) (pr-str e))}))
             all-findings (vec (concat decl-findings
                                       (check-anchors root (:propositions db) read-now
                                                      (support/replaced-ids
                                                       (mapcat :propositions
                                                               (:results (declare/read-project-tolerant
                                                                          host/host (plugins/project-sources root) {})))))
                                       (check-shapes sess db)
                                       (check-packages root)
                                       (check-include root)
                                       (check-models db read-now proj-report)
                                       (check-links read-now repo-paths)
                                       (check-generated root read-now repo-paths)))
             grouped {:expected (filterv #(= :expected (:severity %)) all-findings)
                      :repairable (filterv #(= :repairable (:severity %)) all-findings)
                      :error (filterv #(= :error (:severity %)) all-findings)}
             summary {:expected (count (:expected grouped))
                      :repairable (count (:repairable grouped))
                      :error (count (:error grouped))
                      :total (count all-findings)}
             filtered (if only
                        (get grouped only)
                        all-findings)
             verdict (cond
                       (pos? (:error summary)) "error"
                       (pos? (:repairable summary)) "repairable"
                       :else "ok")]
         (cond-> {:root (str root)
                  :verdict verdict
                  :ok? (zero? (:error summary))
                  :summary summary
                  :by-severity grouped
                  :findings filtered}
           compact-res (assoc :compact compact-res)))
       (finally
         (session/close! (:session info)))))))
