(ns apos.docs
  "Ring 3 package `apos/docs`: reads the desk atoms (`desk/atoms/**/*.md`,
   source of truth, untouched) into `apos.onto` propositions, binds them to
   their SHACL shapes with `def-projection`, and generates the equivalent of
   the sldb build (`kbs/apos/`) under `kbs/apos-kimun/` with one
   `(generated …)` recipe per document. The provenance prose parser and the
   citation/coverage renderers are ports of `kbs/kb_models/provenance.py`
   and `tutor.branches` (anchoring fields stay empty: the ingest step owns
   them in the kimun design, see the spike report)."
  {:iri "urn:kimun:pkg:apos:docs:" :how :declared :by "apos"}
  (:require [vocab.rdf :as rdf]
            [vocab.dcterms :as dcterms]
            [apos.onto :as onto]))

;; ---------------------------------------------------------------------------
;; Small text helpers (sci-safe subset)

(def ^:private accent-fold
  {\á "a" \é "e" \í "i" \ó "o" \ú "u" \ü "u" \ñ "n"
   \Á "A" \É "E" \Í "I" \Ó "O" \Ú "U" \Ü "U" \Ñ "N"})

(defn- strip-accents [s]
  (apply str (map #(get accent-fold % (str %)) (str s))))

(defn- section-text [doc title]
  (let [sec (first (filter #(= title (:title %)) (:sections doc)))]
    (when sec (clojure.string/trim (str (:text sec))))))

(defn- yaml-str [v]
  (let [s (str v)]
    (cond
      (or (clojure.string/blank? s)
          (re-find #"(:\s|:\s*$|[#\[\]{}&*?|>'\"%@`])" s)
          (re-find #"^\s|\s$" s)
          (re-find #"^(true|false|null|~|-?[0-9][0-9.]*)$" s)
          (re-find #"^\d{4}-\d{2}-\d{2}" s))
      (str "'" (clojure.string/replace s "'" "''") "'")
      :else s)))

(defn- yaml-list [indent items]
  (apply str (for [i items] (str indent "- " (yaml-str i) "\n"))))

;; ---------------------------------------------------------------------------
;; Provenance prose parser — port of parse_provenance_prose (known forms)

(def ^:private default-source "source-arnon-et-al-2014-apos-theory")
(def ^:private named-parts
  [["prefacio" "Prefacio"]
   ["tabla de contenidos" "Tabla de contenidos"]
   ["introduccion" "Introducción"]])

(defn- parse-int [s]
  (reduce (fn [a ch] (+ (* a 10) (- (int ch) 48))) 0 (seq (str s))))

(defn- numbers-in [s]
  (map #(parse-int %) (re-seq #"\d+" (str s))))

(defn- note-from [core]
  (let [clauses (map #(clojure.string/trim (clojure.string/replace % #"^[ .;]+|[ .;]+$" "")) (clojure.string/split core #","))
        pure? (fn [c]
                (boolean (re-matches
                          #"(?i)(?:(?:capitulos?|secciones|seccion|y|e|,|\d+(?:\.\d+)*|del|prefacio|tabla de contenidos|introduccion)\s*)+"
                          (strip-accents (clojure.string/lower-case c)))))
        kept (filter #(and (seq %) (not (pure? %))) clauses)]
    (let [joined (clojure.string/join ", " kept)]
      (when (seq joined) joined))))

(defn parse-provenance-prose
  "desk `## Procedencia` prose -> provenance entry maps (without the anchoring
   fields pages/excerpt/chunk_ids/nouls/anchored, which the ingest owns)."
  [text]
  (let [raw (clojure.string/join " " (clojure.string/split (str (or text "")) #"\s+"))]
    (cond
      (clojure.string/blank? raw)
      []

      (re-find #"(?i)conversaci[oó]n de curaci[oó]n con experto[,:]?\s*(\d{4}-\d{2}-\d{2})?" raw)
      (let [m (re-find #"(?i)conversaci[oó]n de curaci[oó]n con experto[,:]?\s*(\d{4}-\d{2}-\d{2})?" raw)]
        [{:kind "expert" :note (second m)}])

      :else
      (let [core0 (clojure.string/replace raw #"(?i)^\s*fuente principal\s*:\s*" "")
            core1 (clojure.string/replace core0 #"(?i),?\s*(?:en el texto\s+)?extra[ií]do desde(?: el pdf ubicado en)?\s*`[^`]*`\.?\s*$" "")
            core2 (clojure.string/replace core1 #"(?i),?\s*(?:del|en el)\s+libro de arnon et al\.? \(2014\),?" ", ")
            core (clojure.string/trim (clojure.string/replace (clojure.string/replace core2 #"\s*,(\s*,)+" ",") #"^\s*,|[,;.\s]+$" ""))
            chapters (loop [ms (re-seq #"(?i)cap[ií]tulos?\s+((?:\d+)(?:\s*,\s*\d+)*(?:\s*(?:y|e)\s*\d+)?)" core)
                            acc []]
                       (if (seq ms)
                         (recur (rest ms)
                                (reduce (fn [a n] (if (contains? (set a) n) a (conj a n)))
                                        acc (numbers-in (second (first ms)))))
                         acc))
            sections (loop [ms (re-seq #"(?i)secci(?:[oó]n|ones)\s+((?:\d+(?:\.\d+)+)(?:\s*,\s*\d+(?:\.\d+)+)*(?:\s*(?:,\s*)?(?:y|e)\s*\d+(?:\.\d+)+)?)" core)
                            acc []]
                       (if (seq ms)
                         (recur (rest ms)
                                (reduce (fn [a n] (if (contains? (set a) n) a (conj a n)))
                                        acc (re-seq #"\d+(?:\.\d+)+" (second (first ms)))))
                         acc))
            lowered (strip-accents (clojure.string/lower-case core))
            named (mapv second (filter #(clojure.string/includes? lowered (first %)) named-parts))
            named (if (and (some #{"Introducción"} named)
                           (or (seq chapters) (re-find #"(?i)cap[ií]tulo 1\b" core)))
                    (vec (remove #{"Introducción"} named))
                    named)
            chapters (reduce (fn [a s]
                               (let [c (parse-int (first (clojure.string/split (str s) #"\.")))]
                                 (if (contains? (set a) c) a (conj a c))))
                             chapters sections)
            note (note-from core)]
        (if (and (empty? chapters) (empty? sections) (empty? named))
          [{:kind "derived" :note raw}]
          (concat
           (map-indexed (fn [i ch]
                          {:kind "book" :source default-source :chapter ch
                           :sections (vec (filter #(= ch (parse-int (first (clojure.string/split (str %) #"\.")))) sections))
                           :note (when (zero? i) note)})
                        chapters)
           (map (fn [p] {:kind "book" :source default-source :sections [p]
                         :note (when (empty? chapters) note)})
                named)))))))

;; ---------------------------------------------------------------------------
;; Reader: desk/atoms/**/*.md -> apos.onto propositions

(reading (files "desk/atoms/**/*.md")
  (fn [doc]
    (let [front (:front doc)
          id (get front "id")]
      (when id
        (let [atom (symbol id)
              branch? (= "branch" (str (get front "node_type")))
              source? (clojure.string/starts-with? (str (:path doc)) "desk/atoms/sources/")
              cls (cond branch? 'apos.onto/BranchNode
                        source? 'apos.onto/SourceAtom
                        :else 'apos.onto/KnowledgeAtom)]
          (rdf/type atom cls)
          (dcterms/identifier atom (str id))
          (dcterms/title atom (str (get front "title")))
          (when-let [q (get front "five_wh_one_plus")]
            (onto/five-wh-one-plus atom (str q)))
          (doseq [t (get front "tags")] (onto/tag atom (str t)))
          (when-let [p (get front "parent_id")]
            (onto/child-of atom (symbol (str p))))
          (if branch?
            (onto/description atom (str (or (section-text doc "Descripción")
                                           (section-text doc "Respuesta"))))
            (do (onto/answer atom (str (or (section-text doc "Respuesta") "")))
                (let [prose (or (section-text doc "Procedencia") "")]
                  (onto/provenance-text atom prose)
                  (doseq [[i entry] (map-indexed vector (parse-provenance-prose prose))]
                    (let [en (symbol (str id "#prov-" i))]
                      (onto/has-provenance atom en)
                      (rdf/type en 'apos.onto/ProvenanceEntry)
                      (onto/prov-kind en (:kind entry))
                      (when (:source entry) (onto/prov-source en (:source entry)))
                      (when (:chapter entry) (onto/prov-chapter en (str (:chapter entry))))
                      (doseq [s (:sections entry)] (onto/prov-section en (str s)))
                      (when (:note entry) (onto/prov-note en (:note entry)))))))))))))

;; ---------------------------------------------------------------------------
;; Projections (doc fields <-> shape; placement follows desk/atoms)

(def-projection KnowledgeAtomDoc
  "Projection between `desk/atoms/**/*.md` (knowledge) and `apos.onto/KnowledgeAtom` + shape."
  {:class apos.onto/KnowledgeAtom
   :shape apos.onto/KnowledgeAtomShape
   :template "---\nid: ⸢rev•id⸥\ntitle: ⸢rev•title⸥\nfive_wh_one_plus: ⸢rev•five_wh_one_plus⸥\ntags: ⸢rev•tags⸥\nparent_id: ⸢optrev•parent_id⸥\n---\n\n# ⸢render•title⸥\n\n## Respuesta\n\n⸢rev•answer⸥\n\n## Procedencia\n\n⸢rev•provenance-text⸥\n"
   :fields {dcterms/identifier {:key "id" :placement :frontmatter}
            dcterms/title {:key "title" :placement :title}
            apos.onto/five-wh-one-plus {:key "five_wh_one_plus" :placement :frontmatter}
            apos.onto/tag {:key "tags" :placement :frontmatter}
            apos.onto/child-of {:key "parent_id" :placement :frontmatter}
            apos.onto/answer {:key "answer" :placement :section :title "Respuesta"}
            apos.onto/provenance-text {:key "provenance-text" :placement :section :title "Procedencia"}}})

(def-projection BranchDoc
  "Projection between `desk/atoms/branches/*.md` and `apos.onto/BranchNode` + shape."
  {:class apos.onto/BranchNode
   :shape apos.onto/BranchNodeShape
   :template "---\nid: ⸢rev•id⸥\ntitle: ⸢rev•title⸥\ntags: ⸢rev•tags⸥\nparent_id: ⸢optrev•parent_id⸥\n---\n\n# ⸢render•title⸥\n\n## Descripción\n\n⸢rev•description⸥\n"
   :fields {dcterms/identifier {:key "id" :placement :frontmatter}
            dcterms/title {:key "title" :placement :title}
            apos.onto/tag {:key "tags" :placement :frontmatter}
            apos.onto/child-of {:key "parent_id" :placement :frontmatter}
            apos.onto/description {:key "description" :placement :section :title "Descripción"}}})

(rdf/type (files "desk/atoms/branches/*.md") apos.onto/BranchNode)
(rdf/type (files "desk/atoms/sources/**/*.md") apos.onto/SourceAtom)
(rdf/type (files "desk/atoms/apos/**/*.md") apos.onto/KnowledgeAtom)

;; ---------------------------------------------------------------------------
;; Rendering helpers over the ask propositions (ports of the Python renders)

(defn- term-of [node]
  (cond (map? node) (or (:term node) (str node))
        :else (str node)))

(defn- all-props [ask] ((:propositions ask)))

(defn- index-props
  "One-pass index over the ask propositions: {[relation subject-term] [objects]}.
   Recipes must call (:propositions ask) once — each call re-runs the readers."
  [props]
  (reduce (fn [m pr]
            (update m [(:r pr) (term-of (:a pr))] (fn [v] (conj (vec v) (:b pr)))))
          {} props))

(defn- values-in [idx id rel]
  (vec (get idx [rel id])))

(defn- one-in [idx id rel]
  (first (values-in idx id rel)))

(defn- objects-in [idx id rel]
  (vec (map term-of (values-in idx id rel))))

(defn- numeric-section? [s] (boolean (re-matches #"\d+(?:\.\d+)+" (str s))))

(defn- section-key [s]
  (if (numeric-section? s)
    [1 (vec (map #(parse-int %) (clojure.string/split (str s) #"\.")))]
    [0 [(clojure.string/lower-case (str s))]]))

(defn- sort-sections [ss]
  (vec (sort-by section-key (distinct (map str ss)))))

(defn- prov-entries-of [idx id]
  (vec (for [en (objects-in idx id "apos.onto/has-provenance")]
         {:term en
          :kind (one-in idx en "apos.onto/prov-kind")
          :source (one-in idx en "apos.onto/prov-source")
          :chapter (when-let [c (one-in idx en "apos.onto/prov-chapter")]
                     (parse-int c))
          :sections (vec (map str (values-in idx en "apos.onto/prov-section")))
          :note (one-in idx en "apos.onto/prov-note")})))

(def ^:private named-labels #{"Prefacio" "Tabla de contenidos" "Introducción"})

(defn- entry-text [e]
  (let [numeric (vec (filter numeric-section? (:sections e)))
        named (remove numeric-section? (:sections e))
        head (cond (:chapter e) (str "cap. " (:chapter e) (when (seq numeric) (str " §" (clojure.string/join ", " numeric))))
                   (seq numeric) (str "§" (clojure.string/join ", " numeric))
                   :else nil)
        parts (vec (concat (when head [head])
                           (map #(if (contains? named-labels %) (clojure.string/lower-case %) %) named)))
        text (clojure.string/join ", " parts)
        text (if (:note e) (if (seq text) (str text " (" (:note e) ")") (:note e)) text)]
    text))

(defn- render-provenance [entries]
  (if (empty? entries)
    "Sin procedencia registrada."
    (let [pieces (loop [es (seq entries) acc []]
                   (if (empty? es)
                     acc
                     (let [e (first es)]
                       (cond
                         (= "expert" (:kind e))
                         (recur (next es)
                                (conj acc (str "Conversación de curación con experto"
                                               (when (:note e) (str " (" (:note e) ")")))))
                         (= "derived" (:kind e))
                         (recur (next es) (conj acc (or (:note e) "Derivada de otros documentos de la KB")))
                         :else
                         (let [group (take-while #(and (= "book" (:kind %))
                                                       (= (:source %) (:source e)))
                                                 es)
                               inner (clojure.string/join "; " (remove clojure.string/blank? (map entry-text group)))
                               label (if (= default-source (:source e)) "Arnon et al. (2014)" (or (:source e) "fuente no identificada"))]
                           (recur (drop (count group) es)
                                  (conj acc (if (seq inner) (str label ", " inner) label))))))))]
      (let [text (clojure.string/join "; " pieces)]
        (if (clojure.string/ends-with? text ".") text (str text "."))))))

(defn- descendants [props id]
  (let [kids (reduce (fn [m p]
                       (if (= "apos.onto/child-of" (:r p))
                         (update m (term-of (:b p)) conj (term-of (:a p)))
                         m))
                     {} props)]
    (loop [stack (vec (get kids id)) seen #{} acc []]
      (if (empty? stack)
        acc
        (let [x (peek stack) stack (pop stack)]
          (if (contains? seen x)
            (recur stack seen acc)
            (recur (into stack (get kids x)) (conj seen x) (conj acc x))))))))

(defn- coverage-of [idx props branch-id]
  (let [desc (descendants props branch-id)
        atoms (vec (filter (fn [d]
                             (contains? #{"apos.onto/KnowledgeAtom" "apos.onto/SourceAtom"}
                                        (term-of (one-in idx d "vocab.rdf/type"))))
                           desc))
        entries (mapcat #(prov-entries-of idx %) atoms)
        book (filter #(= "book" (:kind %)) entries)
        sources (vec (distinct (keep :source book)))
        chapters (vec (sort (distinct (keep :chapter book))))
        sections (sort-sections (mapcat :sections book))
        sections (vec (filter numeric-section? sections))
        n-expert (count (filter (fn [a] (some #(= "expert" (:kind %)) (prov-entries-of idx a))) atoms))]
    {:sources sources :chapters chapters :sections sections
     :n_atoms (count atoms) :n_expert n-expert :n_unanchored 0}))

(defn- compact-chapters [chapters]
  (let [runs (loop [cs (seq (sort (distinct chapters))) acc [] cur nil]
               (cond (nil? cs) (conj acc cur)
                     (nil? cur) (recur (next cs) acc [(first cs)])
                     (= (first cs) (inc (last cur))) (recur (next cs) acc (conj cur (first cs)))
                     :else (recur (next cs) (conj acc cur) [(first cs)])))
        runs (remove nil? runs)]
    (let [joined (clojure.string/join ", " (map #(if (= 1 (count %)) (str (first %)) (str (first %) "–" (last %))) runs))]
      (if (empty? runs) "" (str "cap. " joined)))))

(defn- compact-sections [sections]
  (let [numeric (sort-sections (filter numeric-section? sections))
        named (remove numeric-section? sections)
        groups (group-by #(first (clojure.string/split % #"\.")) numeric)
        group-texts (if (> (count groups) 4)
                      [(str (count numeric) " secciones")]
                      (map (fn [[_ g]]
                             (let [g (vec g)]
                               (if (> (count g) 3) (str (first g) "–" (last g)) (clojure.string/join ", " g))))
                           groups))
        parts (vec (concat (when (seq numeric) [(str "§" (clojure.string/join ", " group-texts))]) named))]
    (clojure.string/join ", " parts)))

(defn- render-coverage [cov]
  (let [atoms (str (:n_atoms cov) " átomo" (when (not= 1 (:n_atoms cov)) "s"))
        extras (concat (when (pos? (:n_expert cov)) [(str (:n_expert cov) " de conversación con experto")])
                       (when (pos? (:n_unanchored cov)) [(str (:n_unanchored cov) " sin anclaje en la fuente")]))
        tail (str atoms (when (seq extras) (str " (" (clojure.string/join ", " extras) ")")))]
    (if (and (empty? (:sources cov)) (empty? (:chapters cov)) (empty? (:sections cov)))
      (if (pos? (:n_atoms cov)) (str "Agrupa " tail ".") "Rama sin átomos todavía.")
      (let [where (remove clojure.string/blank? [(compact-chapters (:chapters cov))
                                      (compact-sections (:sections cov))])
            label (if (seq (:sources cov))
                    (clojure.string/join ", " (map #(if (= default-source %) "Arnon et al. (2014)" %) (:sources cov)))
                    "la fuente")]
        (str "Cubre " label " " (clojure.string/join ", " where) "; " tail ".")))))

;; ---------------------------------------------------------------------------
;; Document renderers (equivalent of kbs/apos/*.md minus the sldb block)

(defn- class-of [idx id]
  (let [v (one-in idx id "vocab.rdf/type")]
    (cond (map? v) (:term v) :else (str v))))

(defn- prov-yaml [entries]
  (if (empty? entries)
    "provenance: []\n"
    (apply str "provenance:\n"
           (for [e entries]
             (str "- kind: " (:kind e) "\n"
                  (when (:source e) (str "  source: " (:source e) "\n"))
                  (when (:chapter e) (str "  chapter: " (:chapter e) "\n"))
                  (if (seq (:sections e))
                    (apply str "  sections:\n" (for [s (:sections e)] (str "  - " (yaml-str s) "\n")))
                    "  sections: []\n")
                  "  pages: null\n  excerpt: null\n  chunk_ids: []\n  nouls: []\n  anchored: null\n"
                  (when (:note e) (str "  note: " (yaml-str (:note e)) "\n")))))))

(defn render-knowledge [ask id]
  (let [idx (index-props ((:propositions ask)))
        title (one-in idx id "vocab.dcterms/title")
        tags (mapv str (values-in idx id "apos.onto/tag"))
        parent (first (objects-in idx id "apos.onto/child-of"))
        entries (prov-entries-of idx id)]
    (str "---\n"
         "id: " id "\n"
         "title: " (yaml-str title) "\n"
         "five_wh_one_plus: " (one-in idx id "apos.onto/five-wh-one-plus") "\n"
         (if (seq tags) (apply str "tags:\n" (for [t tags] (str "- " (yaml-str t) "\n"))) "tags: []\n")
         (when parent (str "parent: " parent "\n"))
         (prov-yaml entries)
         "---\n\n# " title "\n\n## Respuesta\n\n"
         (clojure.string/trim (str (one-in idx id "apos.onto/answer"))) "\n\n## Procedencia\n\n"
         (render-provenance entries) "\n")))

(defn render-branch [ask id]
  (let [props ((:propositions ask))
        idx (index-props props)
        title (one-in idx id "vocab.dcterms/title")
        tags (mapv str (values-in idx id "apos.onto/tag"))
        parent (first (objects-in idx id "apos.onto/child-of"))
        cov (coverage-of idx props id)]
    (str "---\n"
         "id: " id "\n"
         "title: " (yaml-str title) "\n"
         (if (seq tags) (apply str "tags:\n" (for [t tags] (str "- " (yaml-str t) "\n"))) "tags: []\n")
         (when parent (str "parent: " parent "\n"))
         "coverage:\n"
         (if (seq (:sources cov)) (apply str "  sources:\n" (for [x (:sources cov)] (str "  - " x "\n"))) "  sources: []\n")
         (if (seq (:chapters cov)) (apply str "  chapters:\n" (for [x (:chapters cov)] (str "  - " x "\n"))) "  chapters: []\n")
         (if (seq (:sections cov)) (apply str "  sections:\n" (for [x (:sections cov)] (str "  - " (yaml-str x) "\n"))) "  sections: []\n")
         "  pages: null\n  chunk_ids: []\n"
         "  n_atoms: " (:n_atoms cov) "\n"
         "  n_expert: " (:n_expert cov) "\n"
         "  n_unanchored: " (:n_unanchored cov) "\n"
         "---\n\n# " title "\n\n## Descripción\n\n"
         (clojure.string/trim (str (one-in idx id "apos.onto/description"))) "\n\n## Procedencia\n\n"
         (render-coverage cov) "\n")))

(defn render-relation [ask child parent]
  (let [idx (index-props ((:propositions ask)))]
    (str "---\n"
         "source_id: " (last (clojure.string/split (class-of idx child) #"/")) ":" child "\n"
         "target_id: " (last (clojure.string/split (class-of idx parent) #"/")) ":" parent "\n"
       "relation_type: child_of\ncondition: ''\nattributes: {}\n"
       "---\n\n# " child " child_of " parent "\n\n## Notes\n")))

(def ^:private relation-type-text
  "---\nname: child_of\ndirection: directed\ncardinality: many_to_one\naxis: WHAT\nsource_types:\n- KnowledgeAtom\n- BranchNode\ntarget_types:\n- BranchNode\ncondition: ''\n---\n\n# child_of\n\n## Description\n\nEl origen es un hijo del destino en la taxonomía APOS: un átomo cuelga de una rama, una rama de otra rama. Proyección tipada del `parent_id` de los átomos fuente.\n")

;; --- Tag namespaces: parsed from desk/atoms/tag-namespaces.yaml at recipe time

(defn parse-tag-namespaces [text]
  (loop [lines (seq (clojure.string/split-lines (str text))) cur nil key nil acc {}]
    (if-not lines
      acc
      (let [line (first lines)
            ns-m (re-matches #"^  ([a-z][a-z0-9_]*):$" line)
            key-m (re-matches #"^    ([a-z_]+):\s*(.*)$" line)
            item-m (re-matches #"^    - (.*)$" line)]
        (cond
          ns-m (recur (next lines) (second ns-m) nil (assoc acc (second ns-m) {}))
          (and cur key-m) (recur (next lines) cur (second key-m)
                                 (assoc-in acc [cur (second key-m)]
                                           (if (clojure.string/blank? (nth key-m 2)) [] (nth key-m 2))))
          (and cur item-m) (recur (next lines) cur key
                                  (update-in acc [cur key] conj (second item-m)))
          :else (recur (next lines) cur key acc))))))

(reading (files "desk/atoms/tag-namespaces.yaml")
  (fn [doc]
    (doseq [[nsname spec] (parse-tag-namespaces (:text doc))]
      (let [id (symbol (str "category-" nsname))]
        (rdf/type id 'apos.onto/TagNamespace)
        (dcterms/identifier id (str "category-" nsname))
        (dcterms/title id nsname)
        (onto/namespace-tag id nsname)
        (onto/namespace-kind id "family")
        (doseq [e (get spec "examples")] (onto/namespace-example id (str e)))
        (onto/namespace-meaning id (str (get spec "meaning")))
        (onto/namespace-use-when id (str (get spec "use_when")))
        (onto/namespace-do-not-use-when id (str (get spec "do_not_use_when")))))))

(def ^:private extra-namespaces
  {"node" {:meaning "Rol estructural del documento en la taxonomía (rama)."
           :use_when "El documento es una rama de la taxonomía, no conocimiento."
           :do_not_use_when "El documento responde una pregunta sobre APOS."
           :examples ["node:branch"]}
   "agent" {:meaning "Encuadre de un rol del runtime."
            :use_when "Declara el rol de un agente (tutor)."
            :do_not_use_when "Describe la teoría o la taxonomía."
            :examples ["agent:tutor"]}})

(doseq [[nsname spec] extra-namespaces]
  (let [id (symbol (str "category-" nsname))]
    (rdf/type id 'apos.onto/TagNamespace)
    (dcterms/identifier id (str "category-" nsname))
    (dcterms/title id nsname)
    (onto/namespace-tag id nsname)
    (onto/namespace-kind id "family")
    (doseq [e (:examples spec)] (onto/namespace-example id (str e)))
    (onto/namespace-meaning id (str (:meaning spec)))
    (onto/namespace-use-when id (str (:use_when spec)))
    (onto/namespace-do-not-use-when id (str (:do_not_use_when spec)))))

(defn- namespace-spec [idx nsname]
  (let [id (str "category-" nsname)]
    {:meaning (one-in idx id "apos.onto/namespace-meaning")
     :use_when (one-in idx id "apos.onto/namespace-use-when")
     :do_not_use_when (one-in idx id "apos.onto/namespace-do-not-use-when")
     :examples (vec (map str (values-in idx id "apos.onto/namespace-example")))}))

(defn render-category [ask nsname]
  (let [idx (index-props ((:propositions ask)))
        spec (namespace-spec idx nsname)]
    (str "---\n"
         "id: category-" nsname "\n"
         "title: " nsname "\n"
         "tag: " nsname "\n"
         "kind: family\n"
         "examples:\n" (apply str (for [e (:examples spec)] (str "- " (yaml-str e) "\n")))
         "---\n\n# " nsname "\n\n## Meaning\n\n" (:meaning spec)
         "\n\n## Use When\n\n" (:use_when spec)
         "\n\n## Do Not Use When\n\n" (:do_not_use_when spec) "\n")))

(defn render-tag-namespaces-yaml [ask]
  (let [idx (index-props ((:propositions ask)))]
    (apply str "# Taxonomía de tags de esta KB: un namespace por categoría; el tag se escribe `ns:valor`.\n"
           "# Generado por kimun (`apos/docs`); no editar a mano.\n"
           "namespaces:\n"
           (for [nsname (sort ["agent" "domain" "layer" "node" "system" "topic"])]
             (let [sp (namespace-spec idx nsname)]
               (str "  " nsname ":\n"
                    "    do_not_use_when: " (yaml-str (:do_not_use_when sp)) "\n"
                    "    examples:\n"
                    (apply str (for [e (:examples sp)] (str "    - " (yaml-str e) "\n")))
                    "    meaning: " (yaml-str (:meaning sp)) "\n"
                    "    use_when: " (yaml-str (:use_when sp)) "\n"))))))

;; --- Agent and projection (static shapes; content from the apos pack) ---

(defn- demote-headings [text]
  (clojure.string/replace (str text) #"(?m)^#{1,6}\s+(.+?)\s*$" "**$1**"))

(defn render-agent [ask]
  (let [persona (demote-headings (clojure.string/trim (str ((:text ask) (at "apps/kb_agent/packs/apos/persona.md")))))
        policy (demote-headings (clojure.string/trim (str ((:text ask) (at "apps/kb_agent/packs/apos/prompt_policy.md")))))]
    (str "---\n"
         "id: agent-tutor-apos\ntitle: Tutor APOS\nrole: tutor\nprojection: tutor\n"
         "static:\n- tag: type.knowledge.atom\n  title: Conocimiento APOS\n  render: cited\n"
         "dynamic:\n- question\n- history:6\n"
         "tools: []\non_failure: closed\npolicies:\n- deny_if_no_context\n"
         "tags:\n- agent:tutor\n"
         "provenance: apps/kb_agent/packs/apos/persona.md y prompt_policy.md\n"
         "summary: " (yaml-str "Tutor de la teoría APOS: explica estructuras, mecanismos y descomposición genética citando átomos.") "\n"
         "---\n\n# Tutor APOS\n\n## Framing\n\n" persona
         "\n\n## Instructions\n\n" policy "\n")))

(def ^:private projection-text
  "---\nname: tutor\nstores:\n- local\nmodels:\n- KnowledgeAtom\n- BranchNode\nrelations:\n- name: child_of\n  mode: read\nactions: []\naliases: []\nnaming: {}\ndisplay: {}\nkey: {}\nmatching:\n  neighbors: 3\n  threshold: 0.55\nexposed: false\nmutability: 0\n---\n\n# tutor\n\nLo que ve el rol tutor: todos los átomos de conocimiento (KnowledgeAtom y SourceAtom) y la taxonomía (BranchNode) con sus aristas child_of, en solo lectura.\n")

(def ^:private kb-yaml-text
  "# Lo que esta KB declara de sí misma (contrato kb_version 1, lo lee runtime/kb).\n# Generado por kimun (`apos/docs`); no editar a mano.\nkb:\n  name: apos\n  kb_version: 1\n  models: kb_models\n  pythonpath: ..\n  categories: required\n  materialize:\n    order:\n    - knowledge\n    - sources\n    - taxonomy\n    - ingest\n    - proposed\n  index:\n    models:\n    - KnowledgeAtom\n    text: fields:answer\n    text_id: answer\n    embedder_id: hash:char-ngram-256\n")

;; ---------------------------------------------------------------------------
;; Recipe factories and the generated manifest.
;; kimun registers (generated PATH RECIPE) at declaration-evaluation time, so
;; the list of documents is a literal manifest (id -> desk path class ->
;; output path), mirroring tutor.kb_build.plan. When desk gains an atom, this
;; manifest must gain a line (noted as a finding in the spike report).

(defn- mk-knowledge [id] (fn [ask] (render-knowledge ask id)))
(defn- mk-branch [id] (fn [ask] (render-branch ask id)))
(defn- mk-relation [child parent] (fn [ask] (render-relation ask child parent)))
(defn- mk-category [nsname] (fn [ask] (render-category ask nsname)))

;; Knowledge and source atoms: one generated page per desk file, by members of the
;; read class (kimun 97334dc0). The output path mirrors the desk path, so a new atom
;; appears in `declare generate` and `--check` without touching this file.
(defn- atom-stem [member]
  (clojure.string/replace (last (clojure.string/split member #"/")) #"\.md$" ""))
(defn- knowledge-path [member]
  (clojure.string/replace member #"^desk/atoms/apos/" "kbs/apos-kimun/knowledge/"))
(defn- source-path [member]
  (clojure.string/replace member #"^desk/atoms/sources/" "kbs/apos-kimun/sources/"))
(defn- knowledge-by-member [ask] (render-knowledge ask (atom-stem (:member ask))))
(generated (files "desk/atoms/apos/**/*.md") knowledge-path knowledge-by-member)
(generated (files "desk/atoms/sources/**/*.md") source-path knowledge-by-member)

;; child_of relations and branch pages, by members too (kimun 50acaaff + 0c970936):
;; a two-arity path-fn reads the member's id and parent from what the readings
;; produced for that file, since neither is in the path (desk/atoms/branches/
;; atom-branch-X.md declares id branch-X).
(defn- term-name [x] (str (if (map? x) (:term x) x)))
(defn- prop-of [props rel] (first (filter #(= rel (str (:r %))) props)))
(defn- member-id [props] (some-> (prop-of props "vocab.dcterms/identifier") :b term-name))
(defn- member-id-in [ask member]
  (member-id (filter #(= member (get-in % [:source :path])) ((:propositions ask)))))
(defn- relation-path [_member props]
  (when-let [p (prop-of props "apos.onto/child-of")]
    (str "kbs/apos-kimun/relations/child_of--" (term-name (:a p)) "--" (term-name (:b p)) ".md")))
(defn- relation-by-member [ask]
  (let [idx (index-props ((:propositions ask)))
        child (member-id-in ask (:member ask))]
    (render-relation ask child (first (objects-in idx child "apos.onto/child-of")))))
(defn- branch-path [_member props]
  (when-let [id (member-id props)] (str "kbs/apos-kimun/taxonomy/" id ".md")))
(defn- branch-by-member [ask] (render-branch ask (member-id-in ask (:member ask))))
(generated (files "desk/atoms/**/*.md") relation-path relation-by-member)
(generated (files "desk/atoms/branches/*.md") branch-path branch-by-member)

(generated "kbs/apos-kimun/kgdb/relation_types/child_of.md" (fn [_] relation-type-text))
(generated "kbs/apos-kimun/projections/projection-tutor.md" (fn [_] projection-text))
(generated "kbs/apos-kimun/agent/agent-tutor-apos.md" render-agent)
(generated "kbs/apos-kimun/kb.yaml" (fn [_] kb-yaml-text))
(generated "kbs/apos-kimun/tag-namespaces.yaml" render-tag-namespaces-yaml)
(generated "kbs/apos-kimun/categories/category-agent.md" (mk-category "agent"))
(generated "kbs/apos-kimun/categories/category-domain.md" (mk-category "domain"))
(generated "kbs/apos-kimun/categories/category-layer.md" (mk-category "layer"))
(generated "kbs/apos-kimun/categories/category-node.md" (mk-category "node"))
(generated "kbs/apos-kimun/categories/category-system.md" (mk-category "system"))
(generated "kbs/apos-kimun/categories/category-topic.md" (mk-category "topic"))
