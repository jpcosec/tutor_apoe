(ns legos.lego.core
  "La definicion unica del lego, hecha cumplir. Un lego es una carpeta
   `components/<c>/lego/` con su declaracion (`<c>.clj`), su SelfDoc y su
   paquete Kimun; la declaracion vive en el grafo y se valida de dos formas:

   - SHACL nativo de Kimun (`validate-shapes`, shapes de `legos.onto`):
     reglas L1..L9 y L13, cada una con su id en el `sh:message`;
   - reglas que miran fuera del grafo (archivos), en Clojure: L14..L20.

   El lego de codigo vive en `components/<c>/lego/` (`implements \"component:<c>\"`);
   el lego compuesto, en `legos/compositions/<n>/` (`implements \"composition:<n>\"`),
   con `steps.edn`, `cases.edn` y `reflection.md` (PLAN 23). Las reglas son las
   mismas; solo cambia donde se busca cada cosa.

   `pieces-of` proyecta el grafo a mapas de pieza: el inventario se deriva, no
   se escribe. Los hallazgos son `{:rule \"Ln\" :focus :message}`."
  (:require [babashka.fs :as fs]
            [clojure.edn :as edn]
            [clojure.string :as str]
            [kimun.rdf.interface.engine :as engine]
            [kimun.rdf.interface.process :as process]
            [kimun.session.interface.session :as session]
            [legos.world.interface :as world]))

(def rules
  "Reglas que no son SHACL: id -> texto. Las SHACL viven en `legos.onto`."
  {"L10" "a Self document states exactly one purpose"
   "L11" "a Self document states at least one responsibility"
   "L12" "a Self document states at least one thing its Piece does not do"
   "L14" "the effect `none` is only valid as the sole effect kind of a Piece"
   "L15" "a Piece implemented by `component:<c>` finds components/<c> with an interface exposing `execute`"
   "L16" "every completion test of a Piece names an existing deftest in its component"
   "L17" "the Self document of a Piece exists in the lego folder and its `id` is the Piece id"
   "L18" "a Piece is declared by the package legos.lego/<c> of the folder components/<c>/lego of the component that implements it"
   "L19" "every component with a lego/ folder, and every folder legos/compositions/<n>, is pinned in kimun.lock.edn and declares a Piece, and every `component:<c>` / `composition:<n>` Piece has its folder"
   "L27" "a DataType declared outside the primitives of legos.onto is a record (fields) or a list (items), never both and never neither: `object` without structure is not a type"
   "L28" "a DataType does not contain itself, through fields or items (types are finite trees)"
   "L29" "a Port or Field of type `any` states why (`why-any`)"
   "L30" "the name of a DataType is unique in the graph"
   "L20" "a `composition:<n>` Piece carries reflection.md with its need, abstraction, evidence and prediction sections (encapsulation is reflected, not mechanical)"})

(defn- term-of [x] (if (map? x) (:term x) x))

;; --- declared types (PLAN 24) ------------------------------------------------

(def primitive-types
  "Names of the types without declared structure (`legos.onto/string` ... `legos.onto/any`)."
  #{"string" "number" "boolean" "array" "any"})

(defn- type-index
  "Indexes the type declarations of `db`: `{:name {term name} :fields {term [field-term]}
   :items {term term} :field {field-term {:name :type :required :why}} :why {term text}}`."
  [db]
  (let [by-rel (group-by :r (:propositions db))
        rel (fn [r] (get by-rel (str "legos.onto/" r)))
        one (fn [r] (into {} (for [p (rel r)] [(term-of (:a p)) (:b p)])))
        many (fn [r] (reduce (fn [m p] (update m (term-of (:a p)) (fnil conj []) (term-of (:b p)))) {} (rel r)))
        names (one "datatype-name")
        ftype (one "field-type") fname (one "field-name") freq (one "field-required")]
    {:name names
     :fields (many "datatype-field")
     :items (into {} (for [[k v] (one "datatype-items")] [k (term-of v)]))
     :field (into {} (for [f (keys fname)]
                       [f {:name (get fname f) :type (some-> (get ftype f) term-of) :required (= "true" (get freq f))}]))
     :why (one "why-any")}))

(defn- resolve-type
  "The structure of the DataType `t`: a primitive name (string), or
   `{:kind \"list\" :name :term :items T}`, or `{:kind \"record\" :name :term :fields
   [{:name :type :required}]}`. A type reached again through itself is `{:kind \"ref\" ...}`."
  [idx t path]
  (let [n (get-in idx [:name t])]
    (cond
      (nil? t) nil
      (some #{t} path) {:kind "ref" :name n :term t}
      (and (primitive-types n) (str/starts-with? (str t) "legos.onto/")) n
      (contains? (:items idx) t)
      {:kind "list" :name n :term t :items (resolve-type idx (get-in idx [:items t]) (conj path t))}
      (seq (get-in idx [:fields t]))
      {:kind "record" :name n :term t
       :fields (vec (sort-by :name
                             (for [f (get-in idx [:fields t])
                                   :let [{fname :name ftype :type required :required} (get-in idx [:field f])]]
                               (cond-> {:name fname :type (resolve-type idx ftype (conj path t)) :required required}
                                 (get-in idx [:why f]) (assoc :why (get-in idx [:why f]))))))}
      :else n)))

(defn type-findings
  "Rules L27..L30 over the DataTypes of `db`, and L29 over the ports."
  [db]
  (let [idx (type-index db)
        props (:propositions db)
        typed (fn [cls] (sort (set (map (comp :term :a)
                                        (filter #(and (= "vocab.rdf/type" (:r %)) (= cls (term-of (:b %)))) props)))))
        types (typed "legos.onto/DataType")
        f (fn [rule focus msg] {:rule rule :focus focus :message (str rule ": " msg)})
        primitive? (fn [t] (and (primitive-types (get-in idx [:name t])) (str/starts-with? (str t) "legos.onto/")))
        reaches? (fn [from]
                   (let [next-of (fn [t] (concat (when-let [i (get-in idx [:items t])] [i])
                                                 (keep #(get-in idx [:field % :type]) (get-in idx [:fields t]))))]
                     (loop [frontier (vec (next-of from)) seen #{}]
                       (cond (empty? frontier) false
                             (= from (peek frontier)) true
                             (contains? seen (peek frontier)) (recur (pop frontier) seen)
                             :else (recur (into (pop frontier) (next-of (peek frontier))) (conj seen (peek frontier)))))))
        by-name (group-by (fn [t] (get-in idx [:name t])) types)
        any-users (concat
                   (for [p props :when (= "legos.onto/port-type" (:r p))
                         :when (= "legos.onto/any" (term-of (:b p)))] (term-of (:a p)))
                   (for [[fld {:keys [type]}] (:field idx) :when (= "legos.onto/any" type)] fld))]
    (vec (concat
          (for [t types :when (not (primitive? t))
                :let [fields? (seq (get-in idx [:fields t])) items? (contains? (:items idx) t)]
                :when (or (and fields? items?) (not (or fields? items?)))]
            (f "L27" t (str "DataType " t (if (and fields? items?) " has both fields and items" " has neither fields nor items"))))
          (for [t types :when (reaches? t)]
            (f "L28" t (str "DataType " t " contains itself")))
          (for [x (sort (set any-users)) :when (not (contains? (:why idx) x))]
            (f "L29" x (str x " has type `any` without a `why-any`")))
          (for [[n ts] by-name :when (and n (> (count ts) 1))]
            (f "L30" (first ts) (str "DataType name " (pr-str n) " is declared by " (str/join ", " ts))))))))

(defn types-of
  "`{name resolved-type}` of every DataType declared in `db`."
  [db]
  (let [idx (type-index db)]
    (into (sorted-map) (for [[t n] (:name idx)] [n (resolve-type idx t [])]))))

(defn pieces-of
  "Pieces declared in `db` (a Kimun db or any map with `:propositions`):
   `{piece-id {:id :capability :ports [{:id :direction :name :type}] :inputs
   :outputs :effects :implements :component :completion-tests :self :decl-file}}`.
   Only terms typed `legos.onto/Piece` are pieces."
  [db]
  (let [props (:propositions db)
        by-rel (group-by :r props)
        idx (type-index db)
        rel (fn [r] (get by-rel (str "legos.onto/" r)))
        typed (fn [cls] (set (map (comp :term :a)
                                  (filter #(= cls (term-of (:b %))) (get by-rel "vocab.rdf/type")))))
        piece-ids (typed "legos.onto/Piece")
        port-ids (typed "legos.onto/Port")
        lit (fn [r id] (vec (for [p (rel r) :when (= id (term-of (:a p)))] (:b p))))
        port-attr (fn [r pid] (first (lit r pid)))
        port-of (fn [pid] {:id pid :direction (port-attr "port-direction" pid)
                           :name (port-attr "port-name" pid)
                           :type (resolve-type idx (some-> (port-attr "port-type" pid) term-of) [])})]
    (into (sorted-map)
          (for [id piece-ids
                :let [ports (vec (for [p (rel "port") :when (= id (term-of (:a p)))
                                       :let [pid (term-of (:b p))]
                                       :when (contains? port-ids pid)]
                                   (port-of pid)))
                      impl (first (lit "implements" id))
                      decl (some #(when (= id (term-of (:a %))) (get-in % [:at :file])) (rel "promises"))]]
            [id {:id id
                 :capability (first (lit "promises" id))
                 :ports ports
                 :inputs (vec (for [p ports :when (= "in" (:direction p))] (select-keys p [:name :type])))
                 :outputs (vec (for [p ports :when (= "out" (:direction p))] (select-keys p [:name :type])))
                 :effects (set (lit "effect" id))
                 :implements impl
                 :component (when (some-> impl (str/starts-with? "component:")) (second (str/split impl #":" 2)))
                 :composition (when (some-> impl (str/starts-with? "composition:")) (second (str/split impl #":" 2)))
                 :completion-tests (lit "completion-test" id)
                 :self (first (lit "has-self" id))
                 :decl-file decl}]))))

(defn- rule-of [message] (second (re-find #"^(L\d+):" (str message))))

(defn shacl-findings
  "Runs Kimun's `validate-shapes` over the live session of `world`; returns
   `{:findings [...] :other [...]}`: results whose `sh:message` starts with a
   rule id `Ln` as findings, the rest (shapes without a lego rule) as `:other`.
   Raises when the semantic engine is unavailable (`bb semantic-env`)."
  [world]
  (let [res (:value (session/eval! world '(validate-shapes)))
        rs (:results res)
        shaped (fn [r] {:rule (rule-of (:message r)) :focus (str (:focus r)) :path (str (:path r))
                        :message (:message r)})]
    {:engine (:engine res)
     :findings (vec (keep #(when (rule-of (:message %)) (shaped %)) rs))
     :other (vec (remove #(rule-of (:message %)) (map shaped rs)))}))

(declare lego-dir)

(defn self-docs
  "The Self documents of `db` as the Markdown projection of Kimun read them
   (`legos.docs/SelfDoc`, through the tree-sitter pod): `{rel-path {:id :title
   :purpose :responsibilities :does-not}}`. The frontmatter is not parsed here."
  [db]
  (let [by-rel (group-by :r (:propositions db))
        facts (fn [r] (for [p (get by-rel r)
                            :let [path (get-in p [:a :anchor :path])]
                            :when path]
                        [path (let [b (:b p)] (if (map? b) (or (:literal b) (:term b)) b))]))
        one (fn [r] (reduce (fn [m [path v]] (assoc m path v)) {} (facts r)))
        many (fn [r] (reduce (fn [m [path v]] (update m path (fnil conj []) v)) {} (facts r)))
        id (one "vocab.dcterms/identifier") title (one "vocab.dcterms/title")
        purpose (one "legos.onto/purpose")
        resp (many "legos.onto/responsibility") dn (many "legos.onto/does-not")]
    (into {} (for [path (set (concat (keys id) (keys purpose) (keys resp) (keys dn)))]
               [path {:id (some-> (get id path) str) :title (get title path) :purpose (get purpose path)
                      :responsibilities (get resp path []) :does-not (get dn path [])}]))))

(defn- self-path
  "Project-relative path of the Self document of piece `p`, or nil."
  [root {:keys [self] :as p}]
  (when-let [dir (and self (lego-dir root p))]
    (str (fs/relativize root (fs/path dir (fs/file-name self))))))

(defn- ns->test-file [root comp ns-str]
  (fs/path root "components" comp "test" (str (str/replace (str/replace ns-str "." "/") "-" "_") ".cljc")))

(def compositions-dir
  "Where the folders of composed legos live, relative to the project root."
  "legos/compositions")

(defn lego-dir
  "The folder of piece `p` relative to `root`: `components/<c>/lego` for a
   code lego, `legos/compositions/<n>` for a composed one, nil otherwise."
  [root {:keys [component composition]}]
  (cond component (fs/path root "components" component "lego")
        composition (fs/path root compositions-dir composition)))

(defn- read-edn-file [f]
  (when (fs/regular-file? f)
    (try (edn/read-string (slurp (str f))) (catch Exception _ nil))))

(defn composition-steps
  "The Process of the composed lego `name` under `root` (`steps.edn`:
   `{:steps [...] :result {...}}`), or nil."
  [root name]
  (read-edn-file (fs/path root compositions-dir name "steps.edn")))

(def ^:private reflection-sections
  "The sections `reflection.md` must carry and the headings that name them."
  {:need #"(?i)^##\s+(necesidad|need)\b"
   :abstraction #"(?i)^##\s+(abstracci[oó]n|abstraction)\b"
   :evidence #"(?i)^##\s+(evidencia|evidence)\b"
   :prediction #"(?i)^##\s+(predicci[oó]n|prediction)\b"})

(defn- reflection-gaps
  "Names of the sections of `reflection.md` (text) that are missing or empty."
  [text]
  (let [lines (str/split-lines (str text))
        heads (keep-indexed (fn [i l] (when (re-find #"^##\s" l) i)) lines)
        body-of (fn [re]
                  (when-let [i (first (filter #(re-find re (nth lines %)) heads))]
                    (let [end (or (first (filter #(> % i) heads)) (count lines))]
                      (str/join "\n" (subvec (vec lines) (inc i) end)))))]
    (vec (for [[k re] reflection-sections
               :let [b (body-of re)]
               :when (str/blank? b)]
           (name k)))))

(defn- composition-findings
  "L15, L16 and L20 for a composed piece: its Process, its cases and its reflection."
  [root {:keys [id composition completion-tests]} f]
  (let [dir (fs/path root compositions-dir composition)
        steps (composition-steps root composition)
        cases (read-edn-file (fs/path dir "cases.edn"))
        refl (fs/path dir "reflection.md")]
    (concat
     (when-not (and (map? steps) (seq (:steps steps)) (map? (:result steps)))
       [(f "L15" (str "no " compositions-dir "/" composition "/steps.edn with :steps and :result"))])
     (for [t completion-tests
           :when (not (and (= t (str "cases:" composition))
                           (or (and (map? cases) (seq (:cases cases))) (and (sequential? cases) (seq cases)))))]
       (f "L16" (str "completion test " t " is not cases:" composition " over a non-empty " compositions-dir "/" composition "/cases.edn")))
     (if-not (fs/regular-file? refl)
       [(f "L20" (str "no " compositions-dir "/" composition "/reflection.md"))]
       (when-let [gaps (seq (reflection-gaps (slurp (str refl))))]
         [(f "L20" (str "reflection.md of " id " lacks the sections: " (str/join ", " gaps)))])))))

(defn file-findings
  "Rules L10..L12, L14..L18 and L20 for piece `p` against the files under `root` and the
   Self documents `selfs` (see `self-docs`): L10..L12 over the facts Kimun projected,
   with no parsing here (the same rules are SHACL in `SelfShape`; this copy lets the registry refuse at assembly without the engine)."
  [root selfs {:keys [id effects component composition completion-tests self decl-file] :as p}]
  (let [f (fn [rule msg] {:rule rule :focus id :message (str rule ": " msg)})
        dir (lego-dir root p)
        iface (when component (fs/path root "components" component "src" "legos" (str/replace component "-" "_") "interface.cljc"))
        fm (some->> (self-path root p) (get selfs))
        name (or component composition)]
    (vec
     (concat
      (when (and (contains? effects "none") (> (count effects) 1))
        [(f "L14" "`none` cannot be combined with other effect kinds")])
      (when (and component
                 (not (and iface (fs/regular-file? iface)
                           (re-find #"\(defn\s+execute\b" (slurp (str iface))))))
        [(f "L15" (str "no components/" component "/src/legos/" (str/replace component "-" "_") "/interface.cljc exposing execute"))])
      (when component
        (for [t completion-tests
              :let [[tns tname] (str/split t #"/" 2)
                    tf (ns->test-file root component tns)]
              :when (not (and (fs/regular-file? tf)
                              (re-find (re-pattern (str "\\(deftest\\s+" (java.util.regex.Pattern/quote tname) "(\\s|\\))"))
                                       (slurp (str tf)))))]
          (f "L16" (str "completion test " t " not found under components/" component "/test"))))
      (when composition (composition-findings root p f))
      (cond
        (nil? fm) [(f "L17" (str "Self document missing or not readable by Kimun: " self))]
        (not= id (some-> (:id fm) str)) [(f "L17" (str "Self id " (pr-str (:id fm)) " is not " id))])
      (when fm
        (concat
         (when (str/blank? (str (:purpose fm)))
           [(f "L10" "Self document lacks a purpose")])
         (when-not (seq (:responsibilities fm))
           [(f "L11" "Self document lacks responsibilities")])
         (when-not (seq (:does-not fm))
           [(f "L12" "Self document lacks does_not")])))
      (when (and name decl-file
                 (not= (str decl-file) (str "locked:legos.lego/" name "/" name ".clj")))
        [(f "L18" (str "declared in " decl-file ", not by the package legos.lego/" name " of its own folder"))])))))

(defn- subdirs [d] (if (fs/directory? d) (for [x (fs/list-dir d) :when (fs/directory? x)] x) []))

(defn folder-findings
  "Rule L19, both directions, over the lego folders under `root`:
   `components/<c>/lego` and `legos/compositions/<n>`."
  [root pieces]
  (let [comps-with-lego (set (for [d (subdirs (fs/path root "components"))
                                   :when (fs/directory? (fs/path d "lego"))]
                               (str (fs/file-name d))))
        ;; a folder emptied by an undo (git does not track empty directories) is no lego folder
        comps-composed (set (for [d (subdirs (fs/path root compositions-dir))
                                  :when (some fs/regular-file? (fs/glob d "**"))]
                              (str (fs/file-name d))))
        declared (set (keep :component (vals pieces)))
        declared-comp (set (keep :composition (vals pieces)))
        lock (let [f (fs/path root "kimun.lock.edn")]
               (if (fs/regular-file? f) (edn/read-string (slurp (str f))) []))
        pinned (set (map :path lock))]
    (vec (concat
          (for [c (sort comps-with-lego)
                :when (not (contains? pinned (str "components/" c "/lego")))]
            {:rule "L19" :focus c :message (str "L19: components/" c "/lego is not pinned in kimun.lock.edn")})
          (for [c (sort (remove declared comps-with-lego))]
            {:rule "L19" :focus c :message (str "L19: components/" c "/lego declares no Piece")})
          (for [[id p] pieces :when (and (:component p) (not (comps-with-lego (:component p))))]
            {:rule "L19" :focus id :message (str "L19: Piece " id " has no components/" (:component p) "/lego folder")})
          (for [c (sort comps-composed)
                :when (not (contains? pinned (str compositions-dir "/" c)))]
            {:rule "L19" :focus c :message (str "L19: " compositions-dir "/" c " is not pinned in kimun.lock.edn")})
          (for [c (sort (remove declared-comp comps-composed))]
            {:rule "L19" :focus c :message (str "L19: " compositions-dir "/" c " declares no Piece")})
          (for [[id p] pieces :when (and (:composition p) (not (comps-composed (:composition p))))]
            {:rule "L19" :focus id :message (str "L19: Piece " id " has no " compositions-dir "/" (:composition p) " folder")})))))

(defn uses-findings
  "Rule L13 without the engine: every `uses` of an agent names a declared Piece."
  [db ps]
  (vec (for [p (:propositions db)
             :when (= "legos.onto/uses" (:r p))
             :let [piece (term-of (:b p))]
             :when (not (contains? ps piece))]
         {:rule "L13" :focus (term-of (:a p)) :target piece
          :message (str "L13: an Agent only uses declared Pieces: " piece " is not one")})))

(defn static-findings
  "Every rule that needs no semantic engine (L14..L20 and L13), over the live
   graph of `world`. This is what `legos.registry` checks when it assembles."
  [world]
  (let [root (world/project-root world)
        db (world/db world)
        ps (pieces-of db)
        selfs (self-docs db)]
    (vec (sort-by (juxt :rule :focus)
                  (concat (mapcat #(file-findings root selfs %) (vals ps))
                          (folder-findings root ps)
                          (uses-findings db ps)
                          (type-findings db))))))

(defn validate-graph
  "Validates every Piece declared in the live graph of `world`: SHACL
   (L1..L13) plus the file rules (L14..L20). Returns
   `{:ok bool :findings [{:rule :focus :message}] :pieces n :other [...]}`."
  [world]
  (let [ps (pieces-of (world/db world))
        {:keys [findings other engine]} (shacl-findings world)
        all (vec (sort-by (juxt :rule :focus :message)
                          (distinct (concat findings (static-findings world)))))]
    {:ok (empty? all) :findings all :pieces (count ps) :other other :engine engine}))

(defn describe
  "Piece `p` of `pieces-of` plus what its Self document says (`self-docs`):
   `:purpose`, `:responsibilities` and `:does-not`; for a composed piece also
   its `:composition` spec (`:inputs :outputs :steps :result`, from `steps.edn`)."
  [db root p]
  (let [fm (get (self-docs db) (self-path root p))
        steps (when (:composition p) (composition-steps root (:composition p)))]
    (cond-> (assoc p :purpose (:purpose fm)
                   :responsibilities (vec (:responsibilities fm))
                   :does-not (vec (:does-not fm)))
      steps (assoc :composition (assoc steps :inputs (:inputs p) :outputs (:outputs p))))))

(defn close-engine!
  "Stops the Python semantic process so tests leave nothing running."
  []
  (engine/close (process/engine)))
