(ns kimun.cli.commands.direct
  "Direct-mode commands `extract`, `render`, and `validate`: accept `MODEL`
   as a path ending in `.edn` (loaded directly) or the name of a declared
   `(def-projection ...)` in the project session (`:cli/unknown-model` if absent)."
  (:require [babashka.fs :as fs]
            [kimun.ops.interface.models :as ops-models]
            [cheshire.core :as json]
            [clj-yaml.core :as yaml]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [clojure.walk :as walk]
            [kimun.cli.args :as cli-args]
            [kimun.out.interface.out :as out]
            [kimun.base.interface.err :as err]
            [kimun.ops.interface.plugins :as plugins]))

(def spec
  "Options of the direct commands (merged by `kimun.cli.main`)."
  {:model  {:alias :m :ref "MODEL" :desc "Path to MODEL.edn or declared def-projection name"}
   :input  {:alias :i :ref "FILE"  :desc "Markdown file to extract or validate"}
   :data   {:alias :d :ref "FILE"  :desc "Payload file (.json, .yaml, .yml) to render or validate"}
   :output {:alias :o :ref "FILE"  :desc "Write the result to FILE (`-` = envelope only)"}
   :mode   {:ref "MODE" :desc "validate: render-validity (default) | strict-roundtrip"}})

(defn- file!
  "Resolves existing regular `what` file `path` relative to `cwd`."
  [path cwd what]
  (let [p (fs/absolutize (fs/path (or cwd ".") path))]
    (when-not (fs/regular-file? p)
      (err/raise :docs/no-file (str "no such " what " file: " p) {:path (str p)}))
    (str p)))

(defn- read-data
  "Parses JSON/YAML payload map from `path`."
  [path cwd]
  (let [p (file! path cwd "data")
        text (slurp p)
        v (try
            (if (str/ends-with? p ".json")
              (json/parse-string text)
              (yaml/parse-string text :keywords false))
            (catch Exception e
              (err/raise :validate/bad-data (str "cannot read payload " p ": " (ex-message e)) {:path p})))]
    (when-not (map? v)
      (err/raise :validate/bad-data (str "payload " p " must be a mapping of field -> value") {:path p}))
    (walk/postwalk #(cond (map? %) (into {} %) (seq? %) (vec %) :else %) v)))

(defn- section-hint
  "The hint for `field` when its description says it is read from a section: the extraction
   matches the template's nodes in order, so the body has to be preceded by the template's
   prompt line. Nil for the other placements."
  [field]
  (let [desc (str (:description field))]
    (when (str/includes? desc "(section)")
      (str "«" desc "»: the section body needs the template's prompt line in front of it"))))

(defn- extract-strict
  "Extracts `text` under `d` and raises `:validate/missing` if any `rev` field is nil or blank.
   The raw extraction runs first, so the failure can name where the field lives: a section field
   needs the template's prompt line before its body, and that is invisible in a bare field name
   (2026-12-13: two desk tasks lost their prompts and the projection said only `done_when`)."
  [d text]
  (let [raw (ops-models/extract-raw (:template d) text)
        empty (vec (filter #(contains? #{nil ""} (get raw %)) (ops-models/rev-fields d)))
        by-name (into {} (map (juxt :name identity) (:fields d)))
        hints (into {} (keep (fn [k] (when-let [h (section-hint (get by-name k))] [k h])) empty))]
    (when (seq empty)
      (err/raise :validate/missing
                 (str "the document has no value for required field(s): " (str/join ", " empty)
                      (when (seq hints) (str ". " (str/join "; " (map (fn [[k h]] (str k " — " h)) hints)))))
                 (cond-> {:model (:model/name d) :fields empty}
                   (seq hints) (assoc :sections hints))))
    (ops-models/extract d text)))

(defn resolve-model
  "Resolves `MODEL`: if ending in `.edn`, reads and validates the model descriptor
   file; otherwise looks up a declared `(def-projection ...)` in the project session
   and compiles its descriptor (`:cli/unknown-model` when missing)."
  [model-arg opts {:keys [cwd]}]
  (let [m (or (:model opts) model-arg)]
    (when-not (and (string? m) (not (str/blank? m)))
      (err/raise :cli/usage "missing MODEL (path to .edn or declared projection name)" {}))
    (if (str/ends-with? m ".edn")
      (let [p (file! m cwd "model")]
        (ops-models/validate-descriptor! (edn/read-string (slurp p))))
      (let [root (plugins/project-root (or cwd "."))]
        (plugins/with-project-session
         (str root)
         {:memory true :read-only true :no-reading true}
         (fn [{:keys [session]}]
           (let [db (ops-models/session-db session)
                 proj (get-in db [:projections m])]
             (when-not proj
               (err/raise :cli/unknown-model
                          (str "unknown projection model `" m "`")
                          {:model m}))
             (ops-models/descriptor db proj))))))))

(defn- write-out
  "Writes rendered `text` to `:output` file unless nil or `\"-\"`."
  [opts cwd text]
  (let [o (:output opts)]
    (when (and o (not= "-" o))
      (let [p (str (fs/absolutize (fs/path (or cwd ".") o)))]
        (spit p text)
        p))))

(defn extract-cmd
  "`extract [MODEL] --input doc.md [-o FILE]`: extracts structured fields into `{:model :payload}`."
  [sub opts {:keys [cwd] :as ctx}]
  (let [d (resolve-model sub opts ctx)
        input (or (:input opts) (err/raise :cli/usage "`extract` needs --input FILE" {:command "extract"}))
        payload (extract-strict d (slurp (file! input cwd "input")))
        o (:output opts)
        written (write-out opts cwd (if (and o (re-find #"\.ya?ml$" o))
                                      (yaml/generate-string payload :dumper-options {:flow-style :block})
                                      (json/generate-string payload {:pretty true})))]
    (out/ok "extract" {:data (cond-> {:model (:model/name d) :payload payload}
                               written (assoc :output written))})))

(defn render-cmd
  "`render [MODEL] --data payload.json|yaml [-o FILE]`: compiles payload to Markdown."
  [sub opts {:keys [cwd] :as ctx}]
  (let [d (resolve-model sub opts ctx)
        data (or (:data opts) (err/raise :cli/usage "`render` needs --data FILE" {:command "render"}))
        md (ops-models/render d (read-data data cwd))
        written (write-out opts cwd (str md "\n"))]
    (out/ok "render" {:data (if written {:model (:model/name d) :output written} md)})))

(defn validate-cmd
  "`validate [MODEL] (--input doc.md | --data FILE) [--mode M]`: validates round-trip conformance."
  [sub opts {:keys [cwd] :as ctx}]
  (let [d (resolve-model sub opts ctx)
        mode (case (:mode opts)
               (nil "render-validity") :render-validity
               "strict-roundtrip" :strict-roundtrip
               (err/raise :cli/usage "--mode must be render-validity or strict-roundtrip" {:mode (:mode opts)}))
        _ (when (:input opts) (extract-strict d (slurp (file! (:input opts) cwd "input"))))
        input (cond
                (:input opts) {:markdown (slurp (file! (:input opts) cwd "input"))}
                (:data opts) {:data (read-data (:data opts) cwd)}
                :else (err/raise :cli/usage "`validate` needs --input FILE or --data FILE" {:command "validate"}))
        r (ops-models/validate d input mode)]
    (if (:ok r)
      (out/ok "validate" {:data {:ok true :model (:model/name d) :mode mode :errors []}})
      (out/failure :validate/invalid
                   (str "document does not round-trip under " (:model/name d))
                   {:model (:model/name d) :mode mode :errors (:errors r)}
                   3))))

(defn dispatcher
  "Group dispatcher for `extract`, `render`, and `validate`. The group takes the model as its
   first positional argument and nothing else: an extra one is a mistake, not something to
   ignore (`extract TaskDoc --input doc.md extra` used to answer ok, 2026-12-13)."
  [command]
  (let [f ({"extract" extract-cmd "render" render-cmd "validate" validate-cmd} command)]
    (fn [sub args opts ctx]
      ;; The model arrives as `sub` (`kimun extract TaskDoc …`); any positional after it is extra.
      (when (seq args)
        (cli-args/usage! command sub
                         (str "`" command "` takes at most one MODEL, got "
                              (pr-str (vec (cons sub args))))
                         {:args (vec (cons sub args))}))
      (f sub opts ctx))))
