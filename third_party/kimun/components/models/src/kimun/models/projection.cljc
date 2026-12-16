(ns kimun.models.projection
  "Class + SHACL NodeShape document projections (docs/v2/drafts/diseno-modelo-semantico-del-grafo.md
   §5.8): derives typed document fields from `sh:NodeShape` properties, validates
   projection declarations against their shape (`:projection/field-mismatch`), extracts
   `:observed` propositions from linked files, and deterministically renders Clojure
   field maps to Markdown (`render`)."
  (:require [clojure.set :as set]
            [clojure.string :as str]
            [kimun.base.interface.err :as err]
            [kimun.graph.interface.db :as db]
            [kimun.graph.interface.hierarchy :as hierarchy]
            [kimun.graph.interface.literal :as literal]
            [kimun.graph.interface.odrl :as odrl]
            [kimun.models.descriptor :as descriptor]
            [kimun.models.extract :as extract]
            [kimun.models.marker :as marker]
            [kimun.models.render :as model-render]))

(def ^:private xsd-ns
  "W3C XML Schema datatype namespace prefix."
  "http://www.w3.org/2001/XMLSchema#")

(def ^:private kimun-vocab-ns
  "Kimun internal vocabulary URN prefix."
  "urn:kimun:vocab:")

(defn- bnode-term?
  "True when `node` is a compiled blank node `^_[0-9a-f]{20}$`."
  [node]
  (and (map? node) (not (:iri node)) (string? (:term node))
       (re-matches #"^_[0-9a-f]{20}$" (:term node))))

(defn- node-shape-prop?
  "True when proposition `p` declares a `sh:NodeShape` type binding."
  [p]
  (and (contains? #{"isa" "rdf/type" "vocab.rdf/type"} (:r p))
       (= {:term "vocab.sh/NodeShape"} (:b p))))

(defn- term->string
  "Normalizes a `:term` / `:iri` node to Kimun `ctx/name` when under `kimun-vocab-ns`."
  [node]
  (when (and (map? node) (string? (:term node)))
    (let [t (:term node)]
      (if (str/starts-with? t kimun-vocab-ns)
        (str "kimun/" (subs t (count kimun-vocab-ns)))
        t))))

(defn- parse-int-val
  "Extracts integer value from raw integer, string, or typed `xsd:integer` literal map."
  [v]
  (cond
    (integer? v) v
    (and (map? v) (:literal v)) (parse-long (str/trim (str (:literal v))))
    (string? v) (when (re-matches #"\s*-?\d+\s*" v) (parse-long (str/trim v)))
    :else nil))

(defn- scalar-str
  "Extracts string value from raw scalar or `:literal` map."
  [v]
  (cond
    (string? v) v
    (and (map? v) (contains? v :literal)) (str (:literal v))
    (keyword? v) (if-let [n (namespace v)] (str n "/" (name v)) (name v))
    (symbol? v) (str v)
    (some? v) (str v)
    :else nil))

(defn- normalize-xsd
  "Normalizes an XSD datatype term/IRI to canonical `\"xsd:<Type>\"` if present
   in `kimun.kernel.graph.literal/datatypes`, else nil."
  [node]
  (when-let [s (or (term->string node) (scalar-str node))]
    (let [dt (cond
               (str/starts-with? s xsd-ns) (str "xsd:" (subs s (count xsd-ns)))
               (str/starts-with? s "xsd/") (str "xsd:" (subs s 4))
               (str/starts-with? s "vocab.xsd/") (str "xsd:" (subs s 10))
               (str/starts-with? s "xsd:") s
               :else nil)]
      (when (contains? literal/datatypes dt)
        dt))))

(defn- pred-val
  "Finds the first proposition object matching any predicate string in `preds`."
  [props preds]
  (some (fn [p] (when (contains? preds (:r p)) (:b p))) props))

(defn- skos-label
  "Looks up `vocab.skos/prefLabel` for `term-node` in `by-subj`, defaulting to its local name."
  [by-subj term-node]
  (let [t (:term term-node)
        ps (get by-subj term-node)
        lbl (some (fn [p]
                    (when (contains? #{"vocab.skos/prefLabel" "skos/prefLabel"} (:r p))
                      (scalar-str (:b p))))
                  ps)]
    (or lbl
        (when (string? t)
          (let [base (last (str/split t #"/"))]
            (if-let [i (str/index-of base "-")]
              (subs base (inc i))
              base))))))

(defn- find-shape-root
  "Locates the `sh:NodeShape` root `{:term ...}` matching `shape-name` in `db`, or nil."
  [db shape-name]
  (let [sname (str shape-name)]
    (some (fn [p]
            (when (and (node-shape-prop? p) (string? (get-in p [:a :term])))
              (let [t (get-in p [:a :term])]
                (when (or (= t sname) (str/ends-with? t (str "/" sname)))
                  (:a p)))))
          (:propositions db))))

(defn fields-from-shape
  "Derives ordered SHACL property field descriptors from `sh:NodeShape` `shape-name`
   in `db`: `:path`, `:name`, `:min-count`, `:max-count`, `:required?`, `:single?`,
   `:datatype`, `:in`, `:class`, `:node-kind`, `:pattern`, and `:rel-kind`.
   Returns nil when `shape-name` does not exist in `db`."
  [db shape-name]
  (when-let [root (find-shape-root db shape-name)]
    (let [by-subj (group-by :a (:propositions db))
          prop-edges (filter #(contains? #{"vocab.sh/property" "sh/property"} (:r %))
                             (get by-subj root))]
      (vec
       (keep (fn [edge]
               (let [pb (:b edge)
                     ps (get by-subj pb)
                     path-str (term->string (pred-val ps #{"vocab.sh/path" "sh/path"}))]
                 (when path-str
                   (let [local (last (str/split path-str #"/"))
                         min-c (parse-int-val (pred-val ps #{"vocab.sh/minCount" "sh/minCount"}))
                         max-c (parse-int-val (pred-val ps #{"vocab.sh/maxCount" "sh/maxCount"}))
                         dt (normalize-xsd (pred-val ps #{"vocab.sh/datatype" "sh/datatype"}))
                         sh-cls (term->string (pred-val ps #{"vocab.sh/class" "sh/class"}))
                         nk (term->string (pred-val ps #{"vocab.sh/nodeKind" "sh/nodeKind"}))
                         pat (scalar-str (pred-val ps #{"vocab.sh/pattern" "sh/pattern"}))
                         in-raw (pred-val ps #{"vocab.sh/in" "sh/in"})
                         in-vals (when (vector? in-raw)
                                   (mapv (fn [el]
                                           (if (and (map? el) (:term el))
                                             {:value el :term (:term el) :label (skos-label by-subj el) :skos? true}
                                             {:value el :label (scalar-str el) :skos? false}))
                                         in-raw))]
                     {:path path-str
                      :name local
                      :min-count min-c
                      :max-count max-c
                      :required? (boolean (and min-c (>= min-c 1)))
                      :single? (= 1 max-c)
                      :datatype dt
                      :in in-vals
                      :class sh-cls
                      :node-kind nk
                      :pattern pat
                      :rel-kind (get-in db [:relations path-str :kind] :property)}))))
             prop-edges)))))

(defn projection-shape-fields
  "The field descriptors (`fields-from-shape`) that apply to the documents of
   projection `proj`: those of its own `:shape` first, then those of every
   other `sh:NodeShape` whose `sh:targetClass` is a strict superclass of its
   `:class` (SHACL: a shape targeting a class applies to the instances of its
   subclasses), in shape-name order; a path keeps its first descriptor. Nil
   when its own shape does not exist."
  [db proj]
  (let [own (get-in proj [:spec :shape])
        cls (get-in proj [:spec :class])
        hidx (hierarchy/db-index db)
        inherited (->> (:propositions db)
                       (keep (fn [p]
                               (when (contains? #{"vocab.sh/targetClass" "sh/targetClass"} (:r p))
                                 (let [s (term->string (:a p))
                                       c (term->string (:b p))]
                                   (when (and s c (not= s own) (not= c cls) (hierarchy/descends? hidx c false cls))
                                     s)))))
                       distinct
                       sort)]
    (when-let [fs (fields-from-shape db own)]
      (reduce (fn [acc f] (if (some #(= (:path f) (:path %)) acc) acc (conj acc f)))
              fs
              (mapcat #(fields-from-shape db %) inherited)))))

(defn validate-projection!
  "Verifies bidirectional field parity between `(def-projection ...)` and its
   `sh:NodeShape` (with the shapes of its superclasses, `projection-shape-fields`): every field in `:fields` must have a `sh:property` in the shape,
   and every required `sh:property` (`minCount >= 1`) must have a place in `:fields`;
   otherwise raises `:projection/field-mismatch`."
  [db proj]
  (let [pname (:name proj)
        sname (get-in proj [:spec :shape])
        pfields (get-in proj [:spec :fields])
        sfields (projection-shape-fields db proj)]
    (when (nil? sfields)
      (err/raise :projection/field-mismatch
                 (str "projection `" pname "` references missing shape `" sname "`")
                 {:projection pname :shape sname :reason :missing-shape}))
    (let [sby (into {} (map (fn [f] [(:path f) f])) sfields)]
      (doseq [p (sort (keys pfields))]
        (when-not (contains? sby p)
          (err/raise :projection/field-mismatch
                     (str "projection `" pname "` declares field `" p "` not found in shape `" sname "`")
                     {:projection pname :shape sname :path p :reason :missing-in-shape})))
      (doseq [{:keys [path required?]} sfields]
        (when (and required? (not (contains? pfields path)))
          (err/raise :projection/field-mismatch
                     (str "shape `" sname "` requires `" path "` (sh:minCount >= 1) but projection `" pname "` omits it from :fields")
                     {:projection pname :shape sname :path path :reason :missing-in-projection}))))
    proj))

(defn validate-projections!
  "Validates all declared projections in `db` against their `sh:NodeShape`s."
  [db]
  (doseq [proj (db/projections db)]
    (validate-projection! db proj))
  db)

(defn- field-specs
  "Joined ordered list of projection field entries merging shape constraints
   with projection `:fields` layout (`:key`, `:placement`, `:title`)."
  [db proj]
  (let [sfields (projection-shape-fields db proj)
        pfields (get-in proj [:spec :fields])]
    (vec
     (for [sf sfields
           :let [pf (get pfields (:path sf))]
           :when pf]
       (assoc sf
              :key (or (:key pf) (:name sf))
              :placement (:placement pf)
              :title (:title pf))))))

(defn- shape-type->descriptor-type
  "Maps a SHACL property shape entry to a `kimun.lib.models.descriptor` `:type`."
  [{:keys [single? datatype in class placement]}]
  (let [base (cond
               (seq in) (into [:enum] (map :label) in)
               class [:ref class]
               (contains? #{"xsd:integer" "xsd:nonNegativeInteger"} datatype) :int
               (= "xsd:boolean" datatype) :bool
               (= :section placement) :text
               :else :string)]
    (if single? base [:list base])))

(defn projection-descriptor
  "Compiles a `(def-projection ...)` entry plus its `sh:NodeShape` fields in `db`
   into a validated `kimun.lib.models.descriptor` map."
  [db proj]
  (validate-projection! db proj)
  (let [specs (field-specs db proj)
        desc {:model/name (:name proj)
              :template (get-in proj [:spec :template])
              :fields (mapv (fn [f]
                              {:name (:key f)
                               :type (shape-type->descriptor-type f)
                               :required (boolean (:required? f))
                               :description (str (:path f) " (" (name (:placement f)) ")")})
                            specs)}]
    (descriptor/validate! desc)))

(def ^:private known-losses
  "Categories potentially not preserved by declarative projection round-trips."
  [{:what :unmodeled-frontmatter :reason "claves de frontmatter fuera de la forma SHACL (p.ej. bloque sldb:) no se proyectan"}
   {:what :yaml-comments-and-style :reason "comentarios # del frontmatter y saltos/comillas YAML se normalizan al renderizar"}
   {:what :section-prompts :reason "textos guía de secciones permanecen en la plantilla fija y no son nodos del grafo"}])

(defn projection-rules
  "Declares the bidirectional rules of projection `proj-name` (`{:projection
   :class :shape :rules :conserves :lost :check :roundtrip}`)."
  [db proj-name]
  (let [pname (str proj-name)
        proj (or (get-in db [:projections pname])
                 (err/raise :projection/unknown
                            (str "unknown projection `" pname "`")
                            {:projection pname}))]
    (validate-projection! db proj)
    (let [specs (field-specs db proj)
          ep (let [ep (get-in proj [:spec :edit-policy])]
               ;; an ODRL policy reference resolves to its decision (for an
               ;; edit with no known author: only assignee-less rules apply)
               (if (:policy ep)
                 (let [d (odrl/decision db (:policy ep) nil)]
                   (assoc ep :decision (:decision d) :decided-by (:reason d)))
                 ep))]
      (cond-> {:projection pname
               :class (get-in proj [:spec :class])
               :shape (get-in proj [:spec :shape])
               :rules (mapv (fn [f]
                              (cond-> {:path (:path f)
                                       :key (:key f)
                                       :placement (:placement f)
                                       :required? (:required? f)
                                       :single? (:single? f)}
                                (:title f) (assoc :title (:title f))
                                (:datatype f) (assoc :datatype (:datatype f))
                                (seq (:in f)) (assoc :in (mapv :label (:in f)))
                                (:class f) (assoc :class (:class f))
                                (:pattern f) (assoc :pattern (:pattern f))))
                            specs)
               :conserves [:class-membership :field-values :field-multiplicity :skos-concepts :document-references]
               :lost known-losses
               :check :roundtrip}
        ep (assoc :edit-policy ep)))))

(defn- valid-scalar-value?
  "Checks and normalizes a single value `v` against field spec `f`, returning
   the normalized template value or raising `:projection/bad-value`."
  [pname f v]
  (let [fkey (:key f)
        path (:path f)
        bad (fn [msg]
              (err/raise :projection/bad-value
                         (str "projection `" pname "` field `" fkey "` (" path "): " msg)
                         {:projection pname :field fkey :path path :value v}))]
    (when (or (sequential? v) (map? v) (set? v))
      (when-not (and (map? v) (contains? v :literal))
        (when-not (and (map? v) (contains? v :term))
          (bad (str "expected scalar value, got " (pr-str v))))))
    (let [s (scalar-str v)
          term-str (when (and (map? v) (string? (:term v))) (:term v))]
      (when-let [in-list (seq (:in f))]
        (let [match (some (fn [entry]
                            (when (or (= s (:label entry))
                                      (and term-str (= term-str (:term entry)))
                                      (= s (:term entry)))
                              entry))
                          in-list)]
          (when-not match
            (bad (str "value " (pr-str v) " not in sh:in " (pr-str (mapv :label in-list)))))))
      (when-let [dt (:datatype f)]
        (cond
          (= dt "xsd:boolean")
          (when-not (or (boolean? v) (contains? #{"true" "false" "1" "0"} (str s)))
            (bad (str "expected xsd:boolean, got " (pr-str v))))

          (= dt "xsd:integer")
          (when-not (or (integer? v) (and (string? s) (re-matches (get literal/datatypes dt) s)))
            (bad (str "expected xsd:integer, got " (pr-str v))))

          (= dt "xsd:nonNegativeInteger")
          (when-not (or (and (integer? v) (not (neg? v)))
                        (and (string? s) (re-matches (get literal/datatypes dt) s)))
            (bad (str "expected xsd:nonNegativeInteger, got " (pr-str v))))

          :else
          (let [lex (or s "")]
            (try (literal/check {:literal lex :datatype dt})
                 (catch clojure.lang.ExceptionInfo e
                   (bad (str "invalid " dt " literal " (pr-str v) ": " (ex-message e))))))))
      (when-let [pat (:pattern f)]
        (when-not (re-find (re-pattern pat) (or s ""))
          (bad (str "value " (pr-str v) " does not match sh:pattern `" pat "`"))))
      (cond
        (seq (:in f))
        (let [match (some (fn [entry]
                            (when (or (= s (:label entry))
                                      (and term-str (= term-str (:term entry)))
                                      (= s (:term entry)))
                              entry))
                          (:in f))]
          (:label match))

        (= (:datatype f) "xsd:boolean")
        (if (boolean? v) v (= "true" (str/lower-case (str s))))

        (contains? #{"xsd:integer" "xsd:nonNegativeInteger"} (:datatype f))
        (if (integer? v) v (parse-long (str/trim (str s))))

        (and (map? v) (contains? v :literal))
        (str (:literal v))

        :else v))))

(defn- coerce-with-specs
  "Validates `fields-map` against precomputed projection `specs`, returning a
   string-keyed template payload map or raising `:projection/unknown-field` /
   `:projection/bad-value`."
  [pname specs fields-map]
  (let [by-any (reduce (fn [m f]
                         (-> m
                             (assoc (:key f) f)
                             (assoc (:name f) f)
                             (assoc (:path f) f)))
                       {}
                       specs)
        key-of (fn [k]
                 (cond
                   (string? k) k
                   (keyword? k) (if-let [n (namespace k)] (str n "/" (name k)) (name k))
                   (symbol? k) (str k)
                   :else (str k)))
        norm-in (reduce-kv (fn [m k v]
                             (let [ks (key-of k)
                                   f (get by-any ks)]
                               (when-not f
                                 (err/raise :projection/unknown-field
                                            (str "projection `" pname "` has no field `" ks "`")
                                            {:projection pname :field ks
                                             :allowed (mapv :key specs)}))
                               (assoc m (:key f) v)))
                           {}
                           (or fields-map {}))]
    (reduce (fn [out f]
              (let [fkey (:key f)
                    present? (contains? norm-in fkey)
                    v (get norm-in fkey)]
                (cond
                  (and (or (not present?) (nil? v)) (:required? f))
                  (err/raise :projection/bad-value
                             (str "projection `" pname "` requires field `" fkey "` (" (:path f) ")"
                                  (when (and (= :section (:placement f)) (:title f))
                                    (str ": the document needs a `## " (:title f) "` section whose body "
                                         "comes first, with the template's prompt line in front of it"
                                         " (the projection matches the template's nodes in order)")))
                             (cond-> {:projection pname :field fkey :path (:path f)
                                      :reason :missing-required}
                               (and (= :section (:placement f)) (:title f))
                               (assoc :section (:title f) :prompt "the template's prompt line comes before the body")))

                  (or (not present?) (nil? v))
                  out

                  (:single? f)
                  (assoc out fkey (valid-scalar-value? pname f v))

                  :else
                  (do
                    (when-not (sequential? v)
                      (err/raise :projection/bad-value
                                 (str "projection `" pname "` list field `" fkey "` requires a sequence, got " (pr-str v))
                                 {:projection pname :field fkey :path (:path f) :value v}))
                    (when (and (:required? f) (empty? v))
                      (err/raise :projection/bad-value
                                 (str "projection `" pname "` requires at least 1 item in `" fkey "`")
                                 {:projection pname :field fkey :path (:path f) :reason :missing-required}))
                    (assoc out fkey (mapv #(valid-scalar-value? pname f %) v))))))
            {}
            specs)))

(defn coerce-and-validate-fields
  "Validates `fields-map` against projection `proj-name` and its SHACL shape in `db`,
   returning a string-keyed template payload map or raising `:projection/unknown-field`
   or `:projection/bad-value`."
  [db proj-name fields-map]
  (let [pname (str proj-name)
        proj (or (get-in db [:projections pname])
                 (err/raise :projection/unknown
                            (str "unknown projection `" pname "`")
                            {:projection pname}))
        _ (validate-projection! db proj)
        specs (field-specs db proj)]
    (coerce-with-specs pname specs fields-map)))

(defn- render-with-specs
  "Renders validated `fields-map` using `proj` and precomputed `specs`."
  [proj specs fields-map]
  (let [payload (coerce-with-specs (:name proj) specs fields-map)
        rendered (model-render/render-template (get-in proj [:spec :template]) payload)]
    (if (str/ends-with? rendered "\n")
      rendered
      (str rendered "\n"))))

(defn render
  "Deterministically compiles `fields-map` under projection `proj-name` in `db`
   to UTF-8 Markdown ending in a single newline (`\\n`). Same inputs always
   produce identical bytes."
  [db proj-name fields-map]
  (let [pname (str proj-name)
        proj (get-in db [:projections pname])
        payload (coerce-and-validate-fields db pname fields-map)
        rendered (model-render/render-template (get-in proj [:spec :template]) payload)]
    (if (str/ends-with? rendered "\n")
      rendered
      (str rendered "\n"))))

(defn- regex-escape
  "Escapes regex metacharacter `c`."
  [c]
  (if (contains? #{\\ \. \[ \] \{ \} \( \) \* \+ \? \^ \$ \|} c)
    (str "\\" c)
    (str c)))

(defn- match-glob?
  "Matches relative file path `path` against glob `pattern` (`*`, `**`, `?`)."
  [pattern path]
  (let [pat (-> (str pattern) (str/replace "\\" "/") (str/replace #"^(\./)+" ""))
        p (-> (str path) (str/replace "\\" "/") (str/replace #"^(\./)+" ""))
        cs (vec pat)
        n (count cs)
        rx (loop [i 0 out []]
             (if (>= i n)
               (re-pattern (str "\\A" (apply str out) "\\z"))
               (let [c (nth cs i)]
                 (cond
                   (and (= c \*) (< (inc i) n) (= \* (nth cs (inc i))))
                   (if (and (< (+ i 2) n) (= \/ (nth cs (+ i 2))))
                     (recur (+ i 3) (conj out "(?:.*/)?"))
                     (recur (+ i 2) (conj out ".*")))

                   (= c \*) (recur (inc i) (conj out "[^/]*"))
                   (= c \?) (recur (inc i) (conj out "[^/]"))
                   :else (recur (inc i) (conj out (regex-escape c)))))))]
    (boolean (re-matches rx p))))

(defn- isa-rel?
  "True when proposition `:r` binds a document/files target to a class."
  [r]
  (or (contains? #{"isa" "rdf/type" "vocab.rdf/type"} r)
      (str/ends-with? (str r) "/isa")))

(defn linked-files
  "Returns sorted distinct relative paths from `repo-paths` bound to the class of
   `proj` (or any subclass via `hierarchy/db-index`) through `isa` / `files` / `at`."
  [db repo-paths proj]
  (let [cls (get-in proj [:spec :class])
        hidx (hierarchy/db-index db)]
    (->> (:propositions db)
         (keep (fn [p]
                 (when (and (isa-rel? (:r p))
                            (string? (get-in p [:b :term]))
                            (hierarchy/descends? hidx cls false (get-in p [:b :term])))
                   (cond
                     (string? (get-in p [:a :files]))
                     (let [pat (get-in p [:a :files])]
                       (filter #(match-glob? pat %) repo-paths))

                     (and (string? (get-in p [:a :anchor :path]))
                          (empty? (get-in p [:a :anchor :locator])))
                     (when (some #{(get-in p [:a :anchor :path])} repo-paths)
                       [(get-in p [:a :anchor :path])])

                     :else nil))))
         (apply concat)
         distinct
         sort
         vec)))

(defn assign-projection-files
  "Computes `{proj-name [sorted rel-paths]}` across `projs`, preferring the most
   specific projection class (via `hierarchy/descends?`) when both a superclass
   projection and a strict subclass projection match the same path."
  [db repo-paths projs]
  (let [hidx (hierarchy/db-index db)
        raw-by-proj (into {} (map (fn [p] [(:name p) (set (linked-files db repo-paths p))])) projs)
        most-specific-for
        (fn [rel]
          (let [matches (filterv #(contains? (get raw-by-proj (:name %)) rel) projs)]
            (some (fn [p]
                    (let [pc (get-in p [:spec :class])]
                      (when-not (some (fn [q]
                                        (let [qc (get-in q [:spec :class])]
                                          (and (not= pc qc)
                                               (hierarchy/descends? hidx pc false qc))))
                                      matches)
                        (:name p))))
                  matches)))
        all-paths (distinct (mapcat val raw-by-proj))
        chosen (reduce (fn [m rel]
                         (if-let [pname (most-specific-for rel)]
                           (update m pname (fnil conj []) rel)
                           m))
                       {}
                       all-paths)]
    (into {} (map (fn [p] [(:name p) (vec (sort (get chosen (:name p) [])))])) projs)))

(defn find-projection-for-path
  "Finds the most specific declared projection in `db` whose linked files include `rel-path`, or nil."
  [db repo-paths rel-path]
  (let [norm (-> (str rel-path) (str/replace "\\" "/") (str/replace #"^(\./)+" ""))
        projs (db/projections db)
        assigned (assign-projection-files db (distinct (conj (vec repo-paths) norm)) projs)]
    (some (fn [proj]
            (when (some #{norm} (get assigned (:name proj)))
              proj))
          projs)))

(defn- value->node
  "Encodes one extracted scalar field item into a Kernel DB node according to
   its SHACL property spec `f` (`:in` SKOS concept, `:class` `at:` ref fallback,
   `sh:nodeKind` IRI term, or typed literal per `literal/datatypes`)."
  [f item id->path]
  (let [s (scalar-str item)]
    (cond
      (seq (:in f))
      (if-let [match (some #(when (or (= s (:label %)) (= s (:term %))) %) (:in f))]
        (:value match)
        item)

      (:class f)
      (let [stripped (second (re-matches #"^[A-Z][A-Za-z0-9_]*:(.+)$" (str s)))
            target-path (or (get id->path s)
                            (when stripped (get id->path stripped)))]
        (if target-path
          {:anchor {:path target-path :locator []}}
          item))

      (or (= "vocab.sh/IRI" (:node-kind f)) (= :object (:rel-kind f)))
      {:term (str item)}

      (contains? #{"xsd:integer" "xsd:nonNegativeInteger"} (:datatype f))
      (if (integer? item) item (or (parse-int-val item) item))

      (= "xsd:boolean" (:datatype f))
      (if (boolean? item) item (= "true" (str/lower-case (str s))))

      (and (:datatype f) (not= "xsd:string" (:datatype f)))
      (let [lit {:literal (str s) :datatype (:datatype f)}]
        (try (literal/check lit)
             (catch clojure.lang.ExceptionInfo _ item)))

      :else item)))

(defn- assert-value?
  "True when extracted value `item` should produce a `:observed` proposition."
  [f item]
  (cond
    (nil? item) false
    (string? item) (or (not (str/blank? item))
                       (= "xsd:string" (:datatype f))
                       (boolean (:required? f)))
    :else true))

(defn read-document
  "Parses Markdown `text` of `rel-path` using projection `proj`, returning
   `{:path :projection :payload :ops}` where `:ops` assert `vocab.rdf/type` and
   one `:observed` proposition (`:by \"projection <Nombre>\"`) per valued field."
  ([db proj rel-path text] (read-document db proj rel-path text {}))
  ([db proj rel-path text {:keys [id->path specs payload]}]
   (let [pname (:name proj)
         cls (get-in proj [:spec :class])
         specs (or specs (field-specs db proj))
         raw (or payload (extract/extract-raw (get-in proj [:spec :template]) text))
         anchor {:anchor {:path rel-path :locator []}}
         by-str (str "projection " pname)
         ctx (:context proj)
         class-op {:op :assert
                   :r "vocab.rdf/type"
                   :a anchor
                   :b {:term cls}
                   :context ctx
                   :at {:file rel-path :line 1}
                   :source {:path rel-path}
                   :how :observed
                   :by by-str}
         field-ops
         (for [f specs
               :let [v (get raw (:key f))]
               :when (some? v)
               item (if (:single? f)
                      [v]
                      (if (sequential? v) v [v]))
               :when (assert-value? f item)]
           {:op :assert
            :r (:path f)
            :a anchor
            :b (value->node f item id->path)
            :context ctx
            :at {:file rel-path :line 1}
            :source {:path rel-path}
            :how :observed
            :by by-str})]
     {:path rel-path
      :projection pname
      :payload raw
      :ops (into [class-op] field-ops)})))

(defn- classify-roundtrip-diff
  "Explains byte differences between original file `orig` and deterministic `rendered`."
  [orig rendered]
  (cond
    (= orig rendered) []
    :else
    (let [fm (second (re-find #"(?ms)\A---\r?\n(.*?)\r?\n---" orig))
          orig-secs (set (re-seq #"(?m)^## [^\n]+" orig))
          ren-secs (set (re-seq #"(?m)^## [^\n]+" rendered))
          cats (cond-> []
                 (and fm (re-find #"(?m)^sldb:" fm)) (conj :sldb-frontmatter-block)
                 (and fm (re-find #"(?m)^# " fm)) (conj :frontmatter-comments)
                 (seq (set/difference orig-secs ren-secs)) (conj :extra-unmodeled-sections)
                 (not= (str/trimr orig) (str/trimr rendered)) (conj :yaml-or-section-normalization))]
      (vec (distinct (if (seq cats) cats [:whitespace-or-line-endings]))))))

(defn compare-roundtrip
  "Renders extracted `payload` cleanly back under `proj` in `db` and reports
   `{:path :exact? :semantic? :losses}` against `orig-text`. `:exact?` is byte
   equality (the renderer canonicalizes YAML/sections, so it rarely holds);
   `:semantic?` re-reads the rendered text and compares payloads — when they
   match, the byte diff is normalization only and `:losses` is empty instead
   of a blanket `:yaml-or-section-normalization` (tutor_apoe finding (4))."
  ([db proj rel-path orig-text payload]
   (compare-roundtrip db proj rel-path orig-text payload nil))
  ([db proj rel-path orig-text payload precomputed-specs]
   (let [specs (or precomputed-specs (field-specs db proj))
         clean (fn [pl]
                 (into {}
                       (for [f specs
                             :let [k (:key f)
                                   v (get pl k)]
                             :when (some? v)
                             :when (if (:single? f)
                                     (not (and (not (:required? f))
                                               (= "" v)
                                               (not= "xsd:string" (:datatype f))))
                                     (sequential? v))]
                         [k (if (seq (:in f))
                              (let [m (some #(when (or (= (scalar-str v) (:label %))
                                                       (= (scalar-str v) (:term %)))
                                               %)
                                            (:in f))]
                                (if m (:label m) v))
                              v)])))
         clean-in (clean payload)
         rendered (try
                    (render-with-specs proj specs clean-in)
                    (catch Exception e
                      {:error (ex-message e)}))]
     (if (map? rendered)
       {:path rel-path :exact? false :semantic? false :losses [:validation-failure] :error (:error rendered)}
       (let [exact? (= orig-text rendered)
             semantic? (boolean
                        (and (not exact?)
                             (try (= clean-in
                                     (clean (:payload (read-document db proj rel-path rendered {:specs specs}))))
                                  (catch Exception _ false))))]
         {:path rel-path
          :exact? exact?
          :semantic? semantic?
          :losses (if semantic? [] (classify-roundtrip-diff orig-text rendered))})))))

(defn- projection-cache-key
  "Builds a deterministic cache key map for projection `proj` + `extra` tag."
  [proj extra]
  {:pattern (str "proj:" (:name proj) ":" extra)
   :at (pr-str (:spec proj))
   :context (:context proj)})

(defn ingest-project
  "Two-pass projection reader over all `(def-projection ...)` declarations in `db`.
   Matches linked files from `repo-paths`, reads via `read-now`, resolves document
   references (`id->path`), and emits `:ops`, `:files`, `:read`, `:findings`
   (including `:projection/unreadable`), `:per-projection`, and `:docs`.
   `opts`: `:roundtrip?` (default true) controls whether `compare-roundtrip` runs
   per doc; `:cache` (from `reading-cache/open-cache`) caches unchanged clean git
   blobs by `[spec-key path blob-sha]`; `:known-ids` (`id → path` of the documents
   not in `repo-paths`) lets a subset of documents resolve references to the rest.
   Also returns `:id->path` (known ids merged with the ones read) and `:linked`
   (the set of `repo-paths` some projection reads)."
  ([db repo-paths read-now] (ingest-project db repo-paths read-now {}))
  ([db repo-paths read-now {:keys [roundtrip? cache known-ids] :or {roundtrip? true}}]
   (let [projs (db/projections db)
         _ (validate-projections! db)
         assigned (assign-projection-files db repo-paths projs)
         blob-hashes (:blob-hashes cache)
         rkey-fn (:reader-key cache)
         cget (:get cache)
         cput (:put! cache)
         proj-infos (into {}
                          (map (fn [proj]
                                 [(:name proj)
                                  {:proj proj
                                   :specs (field-specs db proj)
                                   :files (get assigned (:name proj))}]))
                          projs)
         pass1 (reduce (fn [acc proj]
                         (let [pname (:name proj)
                               files (get-in proj-infos [pname :files])
                               tpl (get-in proj [:spec :template])
                               rk (cond (fn? rkey-fn) (rkey-fn (projection-cache-key proj "pass1"))
                                        (some? rkey-fn) (str rkey-fn ":" (:name proj))
                                        :else nil)]
                           (reduce (fn [a rel]
                                     (try
                                       (let [blob (when (and rk blob-hashes) (get blob-hashes rel))
                                             ckey (when blob [rk rel blob])
                                             cached (when (and cget ckey) (cget ckey))]
                                         (if (map? cached)
                                           (cond
                                             (:finding cached)
                                             (update a :findings conj (:finding cached))
                                             :else
                                             (-> a
                                                 (update :raw-docs conj {:proj proj :path rel :text (:text cached) :payload (:payload cached) :blob blob})
                                                 (cond-> (:doc-id cached) (assoc-in [:id->path (:doc-id cached)] rel))))
                                           (let [txt (read-now rel)]
                                             (if-not (string? txt)
                                               (update a :findings conj {:code :projection/unreadable
                                                                         :projection pname
                                                                         :path rel
                                                                         :message (str "unreadable linked file: " rel)})
                                               (let [raw (extract/extract-raw tpl txt)
                                                     doc-id (let [idv (get raw "id")]
                                                              (when (and (string? idv) (not (str/blank? idv)))
                                                                idv))]
                                                 (if (every? #(or (nil? %) (= "" %) (and (coll? %) (empty? %))) (vals raw))
                                                   (let [f {:code :projection/unreadable
                                                            :projection pname
                                                            :path rel
                                                            :message (str "template extracted no fields: " rel)}]
                                                     (when (and cput ckey) (cput ckey {:finding f}))
                                                     (update a :findings conj f))
                                                   (do
                                                     (when (and cput ckey)
                                                       (cput ckey {:text txt :payload raw :doc-id doc-id}))
                                                     (-> a
                                                         (update :raw-docs conj {:proj proj :path rel :text txt :payload raw :blob blob})
                                                         (cond-> doc-id (assoc-in [:id->path doc-id] rel))))))))))
                                       (catch Throwable e
                                         (update a :findings conj {:code :projection/unreadable
                                                                   :projection pname
                                                                   :path rel
                                                                   :message (or (ex-message e) (str e))}))))
                                   acc
                                   files)))
                       {:raw-docs [] :id->path {} :findings []}
                       projs)
         linked (into #{} (mapcat val) assigned)
         id->path (merge (into {} (remove #(contains? linked (val %))) known-ids)
                         (:id->path pass1))
         id-fp (when (seq id->path) (pr-str (sort id->path)))
         docs (mapv (fn [{:keys [proj path text payload blob]}]
                      (let [pname (:name proj)
                            specs (get-in proj-infos [pname :specs])
                            rk2 (when (and rkey-fn blob)
                                  (rkey-fn (projection-cache-key proj (str "pass2:" (boolean roundtrip?) ":" id-fp))))
                            ckey2 (when rk2 [rk2 path blob])
                            cached2 (when (and cget ckey2) (cget ckey2))]
                        (or (:doc cached2)
                            (let [rd (read-document db proj path text {:id->path id->path
                                                                        :specs specs
                                                                        :payload payload})
                                  full (if roundtrip?
                                         (assoc rd :roundtrip (compare-roundtrip db proj path text payload specs))
                                         rd)]
                              (when (and cput ckey2)
                                (cput ckey2 {:doc full}))
                              full))))
                    (:raw-docs pass1))
         all-ops (vec (mapcat :ops docs))
         per-proj (mapv (fn [proj]
                          (let [pname (:name proj)
                                fs (get-in proj-infos [pname :files])
                                matched-docs (filter #(= pname (:projection %)) docs)
                                errs (filter #(= pname (:projection %)) (:findings pass1))]
                            {:projection pname
                             :class (get-in proj [:spec :class])
                             :shape (get-in proj [:spec :shape])
                             :files (count fs)
                             :read (count matched-docs)
                             :unreadable (count errs)}))
                        projs)]
     {:files (count (distinct (mapcat #(get-in proj-infos [(:name %) :files]) projs)))
      :read (count docs)
      :findings (vec (:findings pass1))
      :per-projection per-proj
      :docs docs
      :ops all-ops
      :id->path id->path
      :linked linked})))

(defn project-document
  "Projects `fields-map` under projection `proj-name` in `db` using the uniform
   Ring 3 envelope `{:data :projection :lost :looked :empty-reason}`."
  [db proj-name fields-map]
  (let [pname (str proj-name)
        proj (get-in db [:projections pname])
        fcount (count (or fields-map {}))
        meta-proj {:id (symbol "projection" pname)
                   :rules (when proj (projection-rules db pname))
                   :conserves :part
                   :check :roundtrip
                   :lost known-losses}
        looked {:projection pname :fields fcount}]
    (cond
      (nil? proj)
      {:data nil
       :projection meta-proj
       :lost known-losses
       :looked looked
       :empty-reason "sin-proyeccion"}

      (zero? fcount)
      {:data nil
       :projection meta-proj
       :lost known-losses
       :looked looked
       :empty-reason "campos-vacios"}

      :else
      {:data (render db pname fields-map)
       :projection meta-proj
       :lost known-losses
       :looked looked
       :empty-reason nil})))

(defn ring3-descriptor
  "Returns the Ring 3 executable projection descriptor for declared `proj-name` in `db`."
  [db proj-name]
  (let [pname (str proj-name)
        proj (get-in db [:projections pname])]
    {:id (symbol "projection" pname)
     :requires-ontologies (vec (keep identity [(some-> (:context proj) symbol)]))
     :rules (if proj (:rules (projection-rules db pname)) [])
     :keeps [:frontmatter :title :sections]
     :project (fn [target-db opts]
                (project-document target-db pname (:fields opts)))
     :read-back (fn [target-db out _opts]
                  (when-let [p (get-in target-db [:projections pname])]
                    (when (:data out)
                      (extract/extract-raw (get-in p [:spec :template]) (:data out)))))
     :check-roundtrip (fn [target-db out _opts]
                        (if (nil? (:data out))
                          {:ok true :lost (:lost out)}
                          (let [p (get-in target-db [:projections pname])
                                raw (extract/extract-raw (get-in p [:spec :template]) (:data out))
                                rt (compare-roundtrip target-db p (str pname ".md") (:data out) raw)]
                            {:ok (boolean (:exact? rt))
                             :lost (if (seq (:losses rt)) (:losses rt) (:lost out))})))}))
