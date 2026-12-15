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
  (:require [vocab.dcterms :as dcterms]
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
          (onto/isa atom cls)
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
                      (onto/isa en 'apos.onto/ProvenanceEntry)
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

(onto/isa (files "desk/atoms/branches/*.md") apos.onto/BranchNode)
(onto/isa (files "desk/atoms/sources/**/*.md") apos.onto/SourceAtom)
(onto/isa (files "desk/atoms/apos/**/*.md") apos.onto/KnowledgeAtom)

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
                                        (term-of (one-in idx d "apos.onto/isa"))))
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
  (let [v (one-in idx id "apos.onto/isa")]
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
        (onto/isa id 'apos.onto/TagNamespace)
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
    (onto/isa id 'apos.onto/TagNamespace)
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

(generated "kbs/apos-kimun/knowledge/applications/elementary-math/atom-apos-based-elementary-instruction-can-support-abstract-concepts-beyond-regular-syllabi.md" (mk-knowledge "atom-apos-based-elementary-instruction-can-support-abstract-concepts-beyond-regular-syllabi"))
(generated "kbs/apos-kimun/relations/child_of--atom-apos-based-elementary-instruction-can-support-abstract-concepts-beyond-regular-syllabi--branch-apos-applications-elementary-math.md" (mk-relation "atom-apos-based-elementary-instruction-can-support-abstract-concepts-beyond-regular-syllabi" "branch-apos-applications-elementary-math"))
(generated "kbs/apos-kimun/knowledge/applications/elementary-math/atom-apos-has-applications-in-elementary-and-postsecondary-mathematics.md" (mk-knowledge "atom-apos-has-applications-in-elementary-and-postsecondary-mathematics"))
(generated "kbs/apos-kimun/relations/child_of--atom-apos-has-applications-in-elementary-and-postsecondary-mathematics--branch-apos-applications-elementary-math.md" (mk-relation "atom-apos-has-applications-in-elementary-and-postsecondary-mathematics" "branch-apos-applications-elementary-math"))
(generated "kbs/apos-kimun/knowledge/applications/elementary-math/atom-elementary-school-apos-work-relies-on-concrete-objects-for-action.md" (mk-knowledge "atom-elementary-school-apos-work-relies-on-concrete-objects-for-action"))
(generated "kbs/apos-kimun/relations/child_of--atom-elementary-school-apos-work-relies-on-concrete-objects-for-action--branch-apos-applications-elementary-math.md" (mk-relation "atom-elementary-school-apos-work-relies-on-concrete-objects-for-action" "branch-apos-applications-elementary-math"))
(generated "kbs/apos-kimun/knowledge/applications/elementary-math/atom-imagination-plays-a-substantial-role-in-young-childrens-interiorization.md" (mk-knowledge "atom-imagination-plays-a-substantial-role-in-young-childrens-interiorization"))
(generated "kbs/apos-kimun/relations/child_of--atom-imagination-plays-a-substantial-role-in-young-childrens-interiorization--branch-apos-applications-elementary-math.md" (mk-relation "atom-imagination-plays-a-substantial-role-in-young-childrens-interiorization" "branch-apos-applications-elementary-math"))
(generated "kbs/apos-kimun/knowledge/core-structures/action/atom-action-is-a-core-mental-structure-in-apos.md" (mk-knowledge "atom-action-is-a-core-mental-structure-in-apos"))
(generated "kbs/apos-kimun/relations/child_of--atom-action-is-a-core-mental-structure-in-apos--branch-apos-core-structures-action.md" (mk-relation "atom-action-is-a-core-mental-structure-in-apos" "branch-apos-core-structures-action"))
(generated "kbs/apos-kimun/knowledge/core-structures/action/atom-action-requires-explicit-step-by-step-external-guidance.md" (mk-knowledge "atom-action-requires-explicit-step-by-step-external-guidance"))
(generated "kbs/apos-kimun/relations/child_of--atom-action-requires-explicit-step-by-step-external-guidance--branch-apos-core-structures-action.md" (mk-relation "atom-action-requires-explicit-step-by-step-external-guidance" "branch-apos-core-structures-action"))
(generated "kbs/apos-kimun/knowledge/core-structures/action/atom-apos-defines-four-core-mental-structures.md" (mk-knowledge "atom-apos-defines-four-core-mental-structures"))
(generated "kbs/apos-kimun/relations/child_of--atom-apos-defines-four-core-mental-structures--branch-apos-core-structures-action.md" (mk-relation "atom-apos-defines-four-core-mental-structures" "branch-apos-core-structures-action"))
(generated "kbs/apos-kimun/knowledge/core-structures/object/atom-object-is-a-core-mental-structure-in-apos.md" (mk-knowledge "atom-object-is-a-core-mental-structure-in-apos"))
(generated "kbs/apos-kimun/relations/child_of--atom-object-is-a-core-mental-structure-in-apos--branch-apos-core-structures-object.md" (mk-relation "atom-object-is-a-core-mental-structure-in-apos" "branch-apos-core-structures-object"))
(generated "kbs/apos-kimun/knowledge/core-structures/process/atom-process-allows-mental-control-without-executing-each-step.md" (mk-knowledge "atom-process-allows-mental-control-without-executing-each-step"))
(generated "kbs/apos-kimun/relations/child_of--atom-process-allows-mental-control-without-executing-each-step--branch-apos-core-structures-process.md" (mk-relation "atom-process-allows-mental-control-without-executing-each-step" "branch-apos-core-structures-process"))
(generated "kbs/apos-kimun/knowledge/core-structures/process/atom-process-is-a-core-mental-structure-in-apos.md" (mk-knowledge "atom-process-is-a-core-mental-structure-in-apos"))
(generated "kbs/apos-kimun/relations/child_of--atom-process-is-a-core-mental-structure-in-apos--branch-apos-core-structures-process.md" (mk-relation "atom-process-is-a-core-mental-structure-in-apos" "branch-apos-core-structures-process"))
(generated "kbs/apos-kimun/knowledge/core-structures/schema/atom-schema-is-a-coherent-framework-of-linked-structures.md" (mk-knowledge "atom-schema-is-a-coherent-framework-of-linked-structures"))
(generated "kbs/apos-kimun/relations/child_of--atom-schema-is-a-coherent-framework-of-linked-structures--branch-apos-core-structures-schema.md" (mk-relation "atom-schema-is-a-coherent-framework-of-linked-structures" "branch-apos-core-structures-schema"))
(generated "kbs/apos-kimun/knowledge/core-structures/schema/atom-schema-is-a-core-mental-structure-in-apos.md" (mk-knowledge "atom-schema-is-a-core-mental-structure-in-apos"))
(generated "kbs/apos-kimun/relations/child_of--atom-schema-is-a-core-mental-structure-in-apos--branch-apos-core-structures-schema.md" (mk-relation "atom-schema-is-a-core-mental-structure-in-apos" "branch-apos-core-structures-schema"))
(generated "kbs/apos-kimun/knowledge/foundations/constructivism/atom-apos-is-a-constructivist-theory-of-learning-mathematics.md" (mk-knowledge "atom-apos-is-a-constructivist-theory-of-learning-mathematics"))
(generated "kbs/apos-kimun/relations/child_of--atom-apos-is-a-constructivist-theory-of-learning-mathematics--branch-apos-foundations-constructivism.md" (mk-relation "atom-apos-is-a-constructivist-theory-of-learning-mathematics" "branch-apos-foundations-constructivism"))
(generated "kbs/apos-kimun/knowledge/foundations/constructivism/atom-mental-construction-in-apos-is-spiral-and-enriching.md" (mk-knowledge "atom-mental-construction-in-apos-is-spiral-and-enriching"))
(generated "kbs/apos-kimun/relations/child_of--atom-mental-construction-in-apos-is-spiral-and-enriching--branch-apos-foundations-constructivism.md" (mk-relation "atom-mental-construction-in-apos-is-spiral-and-enriching" "branch-apos-foundations-constructivism"))
(generated "kbs/apos-kimun/knowledge/foundations/historical-development/atom-apos-developed-through-recognizable-historical-periods.md" (mk-knowledge "atom-apos-developed-through-recognizable-historical-periods"))
(generated "kbs/apos-kimun/relations/child_of--atom-apos-developed-through-recognizable-historical-periods--branch-apos-foundations-historical-development.md" (mk-relation "atom-apos-developed-through-recognizable-historical-periods" "branch-apos-foundations-historical-development"))
(generated "kbs/apos-kimun/knowledge/foundations/historical-development/atom-apos-is-a-living-and-revisable-body-of-ideas.md" (mk-knowledge "atom-apos-is-a-living-and-revisable-body-of-ideas"))
(generated "kbs/apos-kimun/relations/child_of--atom-apos-is-a-living-and-revisable-body-of-ideas--branch-apos-foundations-historical-development.md" (mk-relation "atom-apos-is-a-living-and-revisable-body-of-ideas" "branch-apos-foundations-historical-development"))
(generated "kbs/apos-kimun/knowledge/foundations/piaget/atom-apos-is-rooted-in-piagets-work.md" (mk-knowledge "atom-apos-is-rooted-in-piagets-work"))
(generated "kbs/apos-kimun/relations/child_of--atom-apos-is-rooted-in-piagets-work--branch-apos-foundations-piaget.md" (mk-relation "atom-apos-is-rooted-in-piagets-work" "branch-apos-foundations-piaget"))
(generated "kbs/apos-kimun/knowledge/foundations/piaget/atom-piaget-locates-properties-in-actions-on-objects-not-in-objects-alone.md" (mk-knowledge "atom-piaget-locates-properties-in-actions-on-objects-not-in-objects-alone"))
(generated "kbs/apos-kimun/relations/child_of--atom-piaget-locates-properties-in-actions-on-objects-not-in-objects-alone--branch-apos-foundations-piaget.md" (mk-relation "atom-piaget-locates-properties-in-actions-on-objects-not-in-objects-alone" "branch-apos-foundations-piaget"))
(generated "kbs/apos-kimun/knowledge/foundations/reflective-abstraction/atom-reflective-abstraction-has-reflection-and-reorganization-components.md" (mk-knowledge "atom-reflective-abstraction-has-reflection-and-reorganization-components"))
(generated "kbs/apos-kimun/relations/child_of--atom-reflective-abstraction-has-reflection-and-reorganization-components--branch-apos-foundations-reflective-abstraction.md" (mk-relation "atom-reflective-abstraction-has-reflection-and-reorganization-components" "branch-apos-foundations-reflective-abstraction"))
(generated "kbs/apos-kimun/knowledge/foundations/reflective-abstraction/atom-reflective-abstraction-is-a-foundational-idea-for-apos.md" (mk-knowledge "atom-reflective-abstraction-is-a-foundational-idea-for-apos"))
(generated "kbs/apos-kimun/relations/child_of--atom-reflective-abstraction-is-a-foundational-idea-for-apos--branch-apos-foundations-reflective-abstraction.md" (mk-relation "atom-reflective-abstraction-is-a-foundational-idea-for-apos" "branch-apos-foundations-reflective-abstraction"))
(generated "kbs/apos-kimun/knowledge/foundations/reflective-abstraction/atom-reflective-abstraction-is-piagets-main-mechanism-for-logico-mathematical-structures.md" (mk-knowledge "atom-reflective-abstraction-is-piagets-main-mechanism-for-logico-mathematical-structures"))
(generated "kbs/apos-kimun/relations/child_of--atom-reflective-abstraction-is-piagets-main-mechanism-for-logico-mathematical-structures--branch-apos-foundations-reflective-abstraction.md" (mk-relation "atom-reflective-abstraction-is-piagets-main-mechanism-for-logico-mathematical-structures" "branch-apos-foundations-reflective-abstraction"))
(generated "kbs/apos-kimun/knowledge/foundations/rumec/atom-rumec-was-a-major-community-in-apos-development.md" (mk-knowledge "atom-rumec-was-a-major-community-in-apos-development"))
(generated "kbs/apos-kimun/relations/child_of--atom-rumec-was-a-major-community-in-apos-development--branch-apos-foundations-rumec.md" (mk-relation "atom-rumec-was-a-major-community-in-apos-development" "branch-apos-foundations-rumec"))
(generated "kbs/apos-kimun/knowledge/genetic-decomposition/definition/atom-genetic-decomposition-begins-as-a-preliminary-hypothesis.md" (mk-knowledge "atom-genetic-decomposition-begins-as-a-preliminary-hypothesis"))
(generated "kbs/apos-kimun/relations/child_of--atom-genetic-decomposition-begins-as-a-preliminary-hypothesis--branch-apos-genetic-decomposition-definition.md" (mk-relation "atom-genetic-decomposition-begins-as-a-preliminary-hypothesis" "branch-apos-genetic-decomposition-definition"))
(generated "kbs/apos-kimun/knowledge/genetic-decomposition/definition/atom-genetic-decomposition-is-a-central-tool-in-apos.md" (mk-knowledge "atom-genetic-decomposition-is-a-central-tool-in-apos"))
(generated "kbs/apos-kimun/relations/child_of--atom-genetic-decomposition-is-a-central-tool-in-apos--branch-apos-genetic-decomposition-definition.md" (mk-relation "atom-genetic-decomposition-is-a-central-tool-in-apos" "branch-apos-genetic-decomposition-definition"))
(generated "kbs/apos-kimun/knowledge/genetic-decomposition/design/atom-genetic-decomposition-does-not-imply-linear-learning.md" (mk-knowledge "atom-genetic-decomposition-does-not-imply-linear-learning"))
(generated "kbs/apos-kimun/relations/child_of--atom-genetic-decomposition-does-not-imply-linear-learning--branch-apos-genetic-decomposition-design.md" (mk-relation "atom-genetic-decomposition-does-not-imply-linear-learning" "branch-apos-genetic-decomposition-design"))
(generated "kbs/apos-kimun/knowledge/genetic-decomposition/design/atom-genetic-decomposition-may-include-prerequisites-and-performance-differences.md" (mk-knowledge "atom-genetic-decomposition-may-include-prerequisites-and-performance-differences"))
(generated "kbs/apos-kimun/relations/child_of--atom-genetic-decomposition-may-include-prerequisites-and-performance-differences--branch-apos-genetic-decomposition-design.md" (mk-relation "atom-genetic-decomposition-may-include-prerequisites-and-performance-differences" "branch-apos-genetic-decomposition-design"))
(generated "kbs/apos-kimun/knowledge/genetic-decomposition/design/atom-genetic-decomposition-targets-a-generic-student-not-a-specific-one.md" (mk-knowledge "atom-genetic-decomposition-targets-a-generic-student-not-a-specific-one"))
(generated "kbs/apos-kimun/relations/child_of--atom-genetic-decomposition-targets-a-generic-student-not-a-specific-one--branch-apos-genetic-decomposition-design.md" (mk-relation "atom-genetic-decomposition-targets-a-generic-student-not-a-specific-one" "branch-apos-genetic-decomposition-design"))
(generated "kbs/apos-kimun/knowledge/genetic-decomposition/design/atom-genetic-decompositions-can-also-emerge-from-student-data.md" (mk-knowledge "atom-genetic-decompositions-can-also-emerge-from-student-data"))
(generated "kbs/apos-kimun/relations/child_of--atom-genetic-decompositions-can-also-emerge-from-student-data--branch-apos-genetic-decomposition-design.md" (mk-relation "atom-genetic-decompositions-can-also-emerge-from-student-data" "branch-apos-genetic-decomposition-design"))
(generated "kbs/apos-kimun/knowledge/genetic-decomposition/design/atom-historical-development-can-inform-genetic-decomposition-design.md" (mk-knowledge "atom-historical-development-can-inform-genetic-decomposition-design"))
(generated "kbs/apos-kimun/relations/child_of--atom-historical-development-can-inform-genetic-decomposition-design--branch-apos-genetic-decomposition-design.md" (mk-relation "atom-historical-development-can-inform-genetic-decomposition-design" "branch-apos-genetic-decomposition-design"))
(generated "kbs/apos-kimun/knowledge/genetic-decomposition/design/atom-process-labels-should-serve-target-object-in-genetic-decomposition.md" (mk-knowledge "atom-process-labels-should-serve-target-object-in-genetic-decomposition"))
(generated "kbs/apos-kimun/relations/child_of--atom-process-labels-should-serve-target-object-in-genetic-decomposition--branch-apos-genetic-decomposition-design.md" (mk-relation "atom-process-labels-should-serve-target-object-in-genetic-decomposition" "branch-apos-genetic-decomposition-design"))
(generated "kbs/apos-kimun/knowledge/genetic-decomposition/design/atom-textbook-analysis-can-inform-preliminary-genetic-decompositions.md" (mk-knowledge "atom-textbook-analysis-can-inform-preliminary-genetic-decompositions"))
(generated "kbs/apos-kimun/relations/child_of--atom-textbook-analysis-can-inform-preliminary-genetic-decompositions--branch-apos-genetic-decomposition-design.md" (mk-relation "atom-textbook-analysis-can-inform-preliminary-genetic-decompositions" "branch-apos-genetic-decomposition-design"))
(generated "kbs/apos-kimun/knowledge/genetic-decomposition/non-uniqueness/atom-cognitive-path-and-genetic-decomposition-are-not-the-same.md" (mk-knowledge "atom-cognitive-path-and-genetic-decomposition-are-not-the-same"))
(generated "kbs/apos-kimun/relations/child_of--atom-cognitive-path-and-genetic-decomposition-are-not-the-same--branch-apos-genetic-decomposition-non-uniqueness.md" (mk-relation "atom-cognitive-path-and-genetic-decomposition-are-not-the-same" "branch-apos-genetic-decomposition-non-uniqueness"))
(generated "kbs/apos-kimun/knowledge/genetic-decomposition/non-uniqueness/atom-genetic-decompositions-are-not-unique.md" (mk-knowledge "atom-genetic-decompositions-are-not-unique"))
(generated "kbs/apos-kimun/relations/child_of--atom-genetic-decompositions-are-not-unique--branch-apos-genetic-decomposition-non-uniqueness.md" (mk-relation "atom-genetic-decompositions-are-not-unique" "branch-apos-genetic-decomposition-non-uniqueness"))
(generated "kbs/apos-kimun/knowledge/genetic-decomposition/role-in-research/atom-genetic-decomposition-acts-as-a-lens-for-explaining-performance-differences.md" (mk-knowledge "atom-genetic-decomposition-acts-as-a-lens-for-explaining-performance-differences"))
(generated "kbs/apos-kimun/relations/child_of--atom-genetic-decomposition-acts-as-a-lens-for-explaining-performance-differences--branch-apos-genetic-decomposition-role-in-research.md" (mk-relation "atom-genetic-decomposition-acts-as-a-lens-for-explaining-performance-differences" "branch-apos-genetic-decomposition-role-in-research"))
(generated "kbs/apos-kimun/knowledge/genetic-decomposition/role-in-teaching/atom-genetic-decomposition-guides-both-research-and-teaching.md" (mk-knowledge "atom-genetic-decomposition-guides-both-research-and-teaching"))
(generated "kbs/apos-kimun/relations/child_of--atom-genetic-decomposition-guides-both-research-and-teaching--branch-apos-genetic-decomposition-role-in-teaching.md" (mk-relation "atom-genetic-decomposition-guides-both-research-and-teaching" "branch-apos-genetic-decomposition-role-in-teaching"))
(generated "kbs/apos-kimun/knowledge/mathematical-domains/functions/atom-apos-is-demonstrated-through-multiple-mathematical-domains.md" (mk-knowledge "atom-apos-is-demonstrated-through-multiple-mathematical-domains"))
(generated "kbs/apos-kimun/relations/child_of--atom-apos-is-demonstrated-through-multiple-mathematical-domains--branch-apos-mathematical-domains-functions.md" (mk-relation "atom-apos-is-demonstrated-through-multiple-mathematical-domains" "branch-apos-mathematical-domains-functions"))
(generated "kbs/apos-kimun/knowledge/mathematical-domains/functions/atom-function-genetic-decomposition-begins-with-actions-on-elements.md" (mk-knowledge "atom-function-genetic-decomposition-begins-with-actions-on-elements"))
(generated "kbs/apos-kimun/relations/child_of--atom-function-genetic-decomposition-begins-with-actions-on-elements--branch-apos-mathematical-domains-functions.md" (mk-relation "atom-function-genetic-decomposition-begins-with-actions-on-elements" "branch-apos-mathematical-domains-functions"))
(generated "kbs/apos-kimun/knowledge/mathematical-domains/functions/atom-function-object-conception-supports-sets-operations-and-limits-of-functions.md" (mk-knowledge "atom-function-object-conception-supports-sets-operations-and-limits-of-functions"))
(generated "kbs/apos-kimun/relations/child_of--atom-function-object-conception-supports-sets-operations-and-limits-of-functions--branch-apos-mathematical-domains-functions.md" (mk-relation "atom-function-object-conception-supports-sets-operations-and-limits-of-functions" "branch-apos-mathematical-domains-functions"))
(generated "kbs/apos-kimun/knowledge/mathematical-domains/groups/atom-early-group-activities-develop-set-as-process.md" (mk-knowledge "atom-early-group-activities-develop-set-as-process"))
(generated "kbs/apos-kimun/relations/child_of--atom-early-group-activities-develop-set-as-process--branch-apos-mathematical-domains-groups.md" (mk-relation "atom-early-group-activities-develop-set-as-process" "branch-apos-mathematical-domains-groups"))
(generated "kbs/apos-kimun/knowledge/mathematical-domains/groups/atom-group-axiom-checking-coordinates-general-property-checking-with-specific-axioms.md" (mk-knowledge "atom-group-axiom-checking-coordinates-general-property-checking-with-specific-axioms"))
(generated "kbs/apos-kimun/relations/child_of--atom-group-axiom-checking-coordinates-general-property-checking-with-specific-axioms--branch-apos-mathematical-domains-groups.md" (mk-relation "atom-group-axiom-checking-coordinates-general-property-checking-with-specific-axioms" "branch-apos-mathematical-domains-groups"))
(generated "kbs/apos-kimun/knowledge/mathematical-domains/groups/atom-group-concept-is-modeled-as-coordination-of-set-operation-and-axiom-schemas.md" (mk-knowledge "atom-group-concept-is-modeled-as-coordination-of-set-operation-and-axiom-schemas"))
(generated "kbs/apos-kimun/relations/child_of--atom-group-concept-is-modeled-as-coordination-of-set-operation-and-axiom-schemas--branch-apos-mathematical-domains-groups.md" (mk-relation "atom-group-concept-is-modeled-as-coordination-of-set-operation-and-axiom-schemas" "branch-apos-mathematical-domains-groups"))
(generated "kbs/apos-kimun/knowledge/mathematical-domains/induction/atom-induction-genetic-decomposition-requires-function-and-logic-schemas.md" (mk-knowledge "atom-induction-genetic-decomposition-requires-function-and-logic-schemas"))
(generated "kbs/apos-kimun/relations/child_of--atom-induction-genetic-decomposition-requires-function-and-logic-schemas--branch-apos-mathematical-domains-induction.md" (mk-relation "atom-induction-genetic-decomposition-requires-function-and-logic-schemas" "branch-apos-mathematical-domains-induction"))
(generated "kbs/apos-kimun/knowledge/mathematical-domains/infinity/atom-infinite-processes-make-the-process-to-object-transition-especially-difficult.md" (mk-knowledge "atom-infinite-processes-make-the-process-to-object-transition-especially-difficult"))
(generated "kbs/apos-kimun/relations/child_of--atom-infinite-processes-make-the-process-to-object-transition-especially-difficult--branch-apos-mathematical-domains-infinity.md" (mk-relation "atom-infinite-processes-make-the-process-to-object-transition-especially-difficult" "branch-apos-mathematical-domains-infinity"))
(generated "kbs/apos-kimun/knowledge/mathematical-domains/linear-homogeneous-equations/atom-closure-can-support-additive-and-multiplicative-decomposition-in-homogeneous-linear-equations.md" (mk-knowledge "atom-closure-can-support-additive-and-multiplicative-decomposition-in-homogeneous-linear-equations"))
(generated "kbs/apos-kimun/relations/child_of--atom-closure-can-support-additive-and-multiplicative-decomposition-in-homogeneous-linear-equations--branch-apos-mathematical-domains-linear-homogeneous-equations.md" (mk-relation "atom-closure-can-support-additive-and-multiplicative-decomposition-in-homogeneous-linear-equations" "branch-apos-mathematical-domains-linear-homogeneous-equations"))
(generated "kbs/apos-kimun/knowledge/mathematical-domains/linear-homogeneous-equations/atom-homogeneous-linear-equation-example-links-linear-form-de-encapsulation-and-partial-reversal.md" (mk-knowledge "atom-homogeneous-linear-equation-example-links-linear-form-de-encapsulation-and-partial-reversal"))
(generated "kbs/apos-kimun/relations/child_of--atom-homogeneous-linear-equation-example-links-linear-form-de-encapsulation-and-partial-reversal--branch-apos-mathematical-domains-linear-homogeneous-equations.md" (mk-relation "atom-homogeneous-linear-equation-example-links-linear-form-de-encapsulation-and-partial-reversal" "branch-apos-mathematical-domains-linear-homogeneous-equations"))
(generated "kbs/apos-kimun/knowledge/mathematical-domains/repeating-decimals/atom-process-language-about-repeating-decimals-can-block-object-construction.md" (mk-knowledge "atom-process-language-about-repeating-decimals-can-block-object-construction"))
(generated "kbs/apos-kimun/relations/child_of--atom-process-language-about-repeating-decimals-can-block-object-construction--branch-apos-mathematical-domains-repeating-decimals.md" (mk-relation "atom-process-language-about-repeating-decimals-can-block-object-construction" "branch-apos-mathematical-domains-repeating-decimals"))
(generated "kbs/apos-kimun/knowledge/mathematical-domains/repeating-decimals/atom-repeating-decimals-and-infinity-are-key-sites-for-totality.md" (mk-knowledge "atom-repeating-decimals-and-infinity-are-key-sites-for-totality"))
(generated "kbs/apos-kimun/relations/child_of--atom-repeating-decimals-and-infinity-are-key-sites-for-totality--branch-apos-mathematical-domains-repeating-decimals.md" (mk-relation "atom-repeating-decimals-and-infinity-are-key-sites-for-totality" "branch-apos-mathematical-domains-repeating-decimals"))
(generated "kbs/apos-kimun/knowledge/mathematical-domains/spanning-set-and-span/atom-span-and-spanning-set-must-be-differentiated-as-distinct-objects.md" (mk-knowledge "atom-span-and-spanning-set-must-be-differentiated-as-distinct-objects"))
(generated "kbs/apos-kimun/relations/child_of--atom-span-and-spanning-set-must-be-differentiated-as-distinct-objects--branch-apos-mathematical-domains-spanning-set-and-span.md" (mk-relation "atom-span-and-spanning-set-must-be-differentiated-as-distinct-objects" "branch-apos-mathematical-domains-spanning-set-and-span"))
(generated "kbs/apos-kimun/knowledge/mathematical-domains/spanning-set-and-span/atom-span-construction-starts-from-actions-on-linear-combinations.md" (mk-knowledge "atom-span-construction-starts-from-actions-on-linear-combinations"))
(generated "kbs/apos-kimun/relations/child_of--atom-span-construction-starts-from-actions-on-linear-combinations--branch-apos-mathematical-domains-spanning-set-and-span.md" (mk-relation "atom-span-construction-starts-from-actions-on-linear-combinations" "branch-apos-mathematical-domains-spanning-set-and-span"))
(generated "kbs/apos-kimun/knowledge/mathematical-domains/spanning-set-and-span/atom-spanning-set-and-span-require-prerequisites-in-vector-space-variable-and-solution-set.md" (mk-knowledge "atom-spanning-set-and-span-require-prerequisites-in-vector-space-variable-and-solution-set"))
(generated "kbs/apos-kimun/relations/child_of--atom-spanning-set-and-span-require-prerequisites-in-vector-space-variable-and-solution-set--branch-apos-mathematical-domains-spanning-set-and-span.md" (mk-relation "atom-spanning-set-and-span-require-prerequisites-in-vector-space-variable-and-solution-set" "branch-apos-mathematical-domains-spanning-set-and-span"))
(generated "kbs/apos-kimun/knowledge/mechanisms/coordination/atom-coordination-combines-processes-to-build-new-objects-or-processes.md" (mk-knowledge "atom-coordination-combines-processes-to-build-new-objects-or-processes"))
(generated "kbs/apos-kimun/relations/child_of--atom-coordination-combines-processes-to-build-new-objects-or-processes--branch-apos-mechanisms-coordination.md" (mk-relation "atom-coordination-combines-processes-to-build-new-objects-or-processes" "branch-apos-mechanisms-coordination"))
(generated "kbs/apos-kimun/knowledge/mechanisms/de-encapsulation/atom-de-encapsulation-recovers-the-underlying-process-of-an-object.md" (mk-knowledge "atom-de-encapsulation-recovers-the-underlying-process-of-an-object"))
(generated "kbs/apos-kimun/relations/child_of--atom-de-encapsulation-recovers-the-underlying-process-of-an-object--branch-apos-mechanisms-de-encapsulation.md" (mk-relation "atom-de-encapsulation-recovers-the-underlying-process-of-an-object" "branch-apos-mechanisms-de-encapsulation"))
(generated "kbs/apos-kimun/knowledge/mechanisms/encapsulation/atom-encapsulation-is-reported-as-one-of-the-most-difficult-mechanisms.md" (mk-knowledge "atom-encapsulation-is-reported-as-one-of-the-most-difficult-mechanisms"))
(generated "kbs/apos-kimun/relations/child_of--atom-encapsulation-is-reported-as-one-of-the-most-difficult-mechanisms--branch-apos-mechanisms-encapsulation.md" (mk-relation "atom-encapsulation-is-reported-as-one-of-the-most-difficult-mechanisms" "branch-apos-mechanisms-encapsulation"))
(generated "kbs/apos-kimun/knowledge/mechanisms/encapsulation/atom-encapsulation-treats-a-process-as-a-static-entity.md" (mk-knowledge "atom-encapsulation-treats-a-process-as-a-static-entity"))
(generated "kbs/apos-kimun/relations/child_of--atom-encapsulation-treats-a-process-as-a-static-entity--branch-apos-mechanisms-encapsulation.md" (mk-relation "atom-encapsulation-treats-a-process-as-a-static-entity" "branch-apos-mechanisms-encapsulation"))
(generated "kbs/apos-kimun/knowledge/mechanisms/interiorization/atom-apos-uses-specific-mechanisms-to-explain-construction.md" (mk-knowledge "atom-apos-uses-specific-mechanisms-to-explain-construction"))
(generated "kbs/apos-kimun/relations/child_of--atom-apos-uses-specific-mechanisms-to-explain-construction--branch-apos-mechanisms-interiorization.md" (mk-relation "atom-apos-uses-specific-mechanisms-to-explain-construction" "branch-apos-mechanisms-interiorization"))
(generated "kbs/apos-kimun/knowledge/mechanisms/interiorization/atom-interiorization-translates-material-actions-into-processes.md" (mk-knowledge "atom-interiorization-translates-material-actions-into-processes"))
(generated "kbs/apos-kimun/relations/child_of--atom-interiorization-translates-material-actions-into-processes--branch-apos-mechanisms-interiorization.md" (mk-relation "atom-interiorization-translates-material-actions-into-processes" "branch-apos-mechanisms-interiorization"))
(generated "kbs/apos-kimun/knowledge/mechanisms/levels/atom-levels-are-content-specific-while-stages-are-general.md" (mk-knowledge "atom-levels-are-content-specific-while-stages-are-general"))
(generated "kbs/apos-kimun/relations/child_of--atom-levels-are-content-specific-while-stages-are-general--branch-apos-mechanisms-levels.md" (mk-relation "atom-levels-are-content-specific-while-stages-are-general" "branch-apos-mechanisms-levels"))
(generated "kbs/apos-kimun/knowledge/mechanisms/levels/atom-levels-may-appear-or-not-appear-in-observable-data.md" (mk-knowledge "atom-levels-may-appear-or-not-appear-in-observable-data"))
(generated "kbs/apos-kimun/relations/child_of--atom-levels-may-appear-or-not-appear-in-observable-data--branch-apos-mechanisms-levels.md" (mk-relation "atom-levels-may-appear-or-not-appear-in-observable-data" "branch-apos-mechanisms-levels"))
(generated "kbs/apos-kimun/knowledge/mechanisms/reversal/atom-reversal-can-operate-after-de-encapsulation.md" (mk-knowledge "atom-reversal-can-operate-after-de-encapsulation"))
(generated "kbs/apos-kimun/relations/child_of--atom-reversal-can-operate-after-de-encapsulation--branch-apos-mechanisms-reversal.md" (mk-relation "atom-reversal-can-operate-after-de-encapsulation" "branch-apos-mechanisms-reversal"))
(generated "kbs/apos-kimun/knowledge/mechanisms/reversal/atom-reversal-is-central-for-inverses-and-related-constructions.md" (mk-knowledge "atom-reversal-is-central-for-inverses-and-related-constructions"))
(generated "kbs/apos-kimun/relations/child_of--atom-reversal-is-central-for-inverses-and-related-constructions--branch-apos-mechanisms-reversal.md" (mk-relation "atom-reversal-is-central-for-inverses-and-related-constructions" "branch-apos-mechanisms-reversal"))
(generated "kbs/apos-kimun/knowledge/mechanisms/stages/atom-a-stage-cannot-be-skipped-without-loss-of-coherence.md" (mk-knowledge "atom-a-stage-cannot-be-skipped-without-loss-of-coherence"))
(generated "kbs/apos-kimun/relations/child_of--atom-a-stage-cannot-be-skipped-without-loss-of-coherence--branch-apos-mechanisms-stages.md" (mk-relation "atom-a-stage-cannot-be-skipped-without-loss-of-coherence" "branch-apos-mechanisms-stages"))
(generated "kbs/apos-kimun/knowledge/mechanisms/stages/atom-stages-and-levels-organize-developmental-analysis-in-apos.md" (mk-knowledge "atom-stages-and-levels-organize-developmental-analysis-in-apos"))
(generated "kbs/apos-kimun/relations/child_of--atom-stages-and-levels-organize-developmental-analysis-in-apos--branch-apos-mechanisms-stages.md" (mk-relation "atom-stages-and-levels-organize-developmental-analysis-in-apos" "branch-apos-mechanisms-stages"))
(generated "kbs/apos-kimun/knowledge/mechanisms/thematization/atom-thematization-turns-a-schema-into-an-object.md" (mk-knowledge "atom-thematization-turns-a-schema-into-an-object"))
(generated "kbs/apos-kimun/relations/child_of--atom-thematization-turns-a-schema-into-an-object--branch-apos-mechanisms-thematization.md" (mk-relation "atom-thematization-turns-a-schema-into-an-object" "branch-apos-mechanisms-thematization"))
(generated "kbs/apos-kimun/knowledge/mechanisms/totality/atom-totality-is-proposed-to-explain-difficulties-between-process-and-object.md" (mk-knowledge "atom-totality-is-proposed-to-explain-difficulties-between-process-and-object"))
(generated "kbs/apos-kimun/relations/child_of--atom-totality-is-proposed-to-explain-difficulties-between-process-and-object--branch-apos-mechanisms-totality.md" (mk-relation "atom-totality-is-proposed-to-explain-difficulties-between-process-and-object" "branch-apos-mechanisms-totality"))
(generated "kbs/apos-kimun/knowledge/mechanisms/totality/atom-totality-is-treated-as-a-possible-additional-stage.md" (mk-knowledge "atom-totality-is-treated-as-a-possible-additional-stage"))
(generated "kbs/apos-kimun/relations/child_of--atom-totality-is-treated-as-a-possible-additional-stage--branch-apos-mechanisms-totality.md" (mk-relation "atom-totality-is-treated-as-a-possible-additional-stage" "branch-apos-mechanisms-totality"))
(generated "kbs/apos-kimun/knowledge/pedagogy/ace-cycle/atom-ace-cycle-is-the-main-apos-instructional-pattern.md" (mk-knowledge "atom-ace-cycle-is-the-main-apos-instructional-pattern"))
(generated "kbs/apos-kimun/relations/child_of--atom-ace-cycle-is-the-main-apos-instructional-pattern--branch-apos-pedagogy-ace-cycle.md" (mk-relation "atom-ace-cycle-is-the-main-apos-instructional-pattern" "branch-apos-pedagogy-ace-cycle"))
(generated "kbs/apos-kimun/knowledge/pedagogy/activities/atom-ace-activities-prioritize-reflective-abstraction-over-answer-getting.md" (mk-knowledge "atom-ace-activities-prioritize-reflective-abstraction-over-answer-getting"))
(generated "kbs/apos-kimun/relations/child_of--atom-ace-activities-prioritize-reflective-abstraction-over-answer-getting--branch-apos-pedagogy-activities.md" (mk-relation "atom-ace-activities-prioritize-reflective-abstraction-over-answer-getting" "branch-apos-pedagogy-activities"))
(generated "kbs/apos-kimun/knowledge/pedagogy/activities/atom-computer-activities-support-encapsulation-when-processes-become-program-inputs-or-outputs.md" (mk-knowledge "atom-computer-activities-support-encapsulation-when-processes-become-program-inputs-or-outputs"))
(generated "kbs/apos-kimun/relations/child_of--atom-computer-activities-support-encapsulation-when-processes-become-program-inputs-or-outputs--branch-apos-pedagogy-activities.md" (mk-relation "atom-computer-activities-support-encapsulation-when-processes-become-program-inputs-or-outputs" "branch-apos-pedagogy-activities"))
(generated "kbs/apos-kimun/knowledge/pedagogy/activities/atom-computer-activities-support-interiorization-by-generalizing-specific-actions.md" (mk-knowledge "atom-computer-activities-support-interiorization-by-generalizing-specific-actions"))
(generated "kbs/apos-kimun/relations/child_of--atom-computer-activities-support-interiorization-by-generalizing-specific-actions--branch-apos-pedagogy-activities.md" (mk-relation "atom-computer-activities-support-interiorization-by-generalizing-specific-actions" "branch-apos-pedagogy-activities"))
(generated "kbs/apos-kimun/knowledge/pedagogy/activities/atom-transforming-computer-procedures-can-help-students-move-from-process-to-object.md" (mk-knowledge "atom-transforming-computer-procedures-can-help-students-move-from-process-to-object"))
(generated "kbs/apos-kimun/relations/child_of--atom-transforming-computer-procedures-can-help-students-move-from-process-to-object--branch-apos-pedagogy-activities.md" (mk-relation "atom-transforming-computer-procedures-can-help-students-move-from-process-to-object" "branch-apos-pedagogy-activities"))
(generated "kbs/apos-kimun/knowledge/pedagogy/activities/atom-writing-computer-procedures-can-help-students-move-from-action-to-process.md" (mk-knowledge "atom-writing-computer-procedures-can-help-students-move-from-action-to-process"))
(generated "kbs/apos-kimun/relations/child_of--atom-writing-computer-procedures-can-help-students-move-from-action-to-process--branch-apos-pedagogy-activities.md" (mk-relation "atom-writing-computer-procedures-can-help-students-move-from-action-to-process" "branch-apos-pedagogy-activities"))
(generated "kbs/apos-kimun/knowledge/pedagogy/class-discussion/atom-classroom-discussion-helps-students-reflect-on-activity-work.md" (mk-knowledge "atom-classroom-discussion-helps-students-reflect-on-activity-work"))
(generated "kbs/apos-kimun/relations/child_of--atom-classroom-discussion-helps-students-reflect-on-activity-work--branch-apos-pedagogy-class-discussion.md" (mk-relation "atom-classroom-discussion-helps-students-reflect-on-activity-work" "branch-apos-pedagogy-class-discussion"))
(generated "kbs/apos-kimun/knowledge/pedagogy/exercises/atom-exercises-reinforce-constructions-from-activities-and-discussion.md" (mk-knowledge "atom-exercises-reinforce-constructions-from-activities-and-discussion"))
(generated "kbs/apos-kimun/relations/child_of--atom-exercises-reinforce-constructions-from-activities-and-discussion--branch-apos-pedagogy-exercises.md" (mk-relation "atom-exercises-reinforce-constructions-from-activities-and-discussion" "branch-apos-pedagogy-exercises"))
(generated "kbs/apos-kimun/knowledge/pedagogy/isetl/atom-isetl-can-treat-certain-data-types-as-first-class-objects.md" (mk-knowledge "atom-isetl-can-treat-certain-data-types-as-first-class-objects"))
(generated "kbs/apos-kimun/relations/child_of--atom-isetl-can-treat-certain-data-types-as-first-class-objects--branch-apos-pedagogy-isetl.md" (mk-relation "atom-isetl-can-treat-certain-data-types-as-first-class-objects" "branch-apos-pedagogy-isetl"))
(generated "kbs/apos-kimun/knowledge/pedagogy/isetl/atom-isetl-functions-as-a-pedagogical-tool-in-apos-instruction.md" (mk-knowledge "atom-isetl-functions-as-a-pedagogical-tool-in-apos-instruction"))
(generated "kbs/apos-kimun/relations/child_of--atom-isetl-functions-as-a-pedagogical-tool-in-apos-instruction--branch-apos-pedagogy-isetl.md" (mk-relation "atom-isetl-functions-as-a-pedagogical-tool-in-apos-instruction" "branch-apos-pedagogy-isetl"))
(generated "kbs/apos-kimun/knowledge/pedagogy/isetl/atom-isetl-supports-function-as-input-output-and-transformable-entity.md" (mk-knowledge "atom-isetl-supports-function-as-input-output-and-transformable-entity"))
(generated "kbs/apos-kimun/relations/child_of--atom-isetl-supports-function-as-input-output-and-transformable-entity--branch-apos-pedagogy-isetl.md" (mk-relation "atom-isetl-supports-function-as-input-output-and-transformable-entity" "branch-apos-pedagogy-isetl"))
(generated "kbs/apos-kimun/knowledge/pedagogy/isetl/atom-isetl-syntax-stays-close-to-standard-mathematical-notation.md" (mk-knowledge "atom-isetl-syntax-stays-close-to-standard-mathematical-notation"))
(generated "kbs/apos-kimun/relations/child_of--atom-isetl-syntax-stays-close-to-standard-mathematical-notation--branch-apos-pedagogy-isetl.md" (mk-relation "atom-isetl-syntax-stays-close-to-standard-mathematical-notation" "branch-apos-pedagogy-isetl"))
(generated "kbs/apos-kimun/knowledge/research/data-collection/atom-apos-interviews-use-prompting-to-probe-construction-in-progress.md" (mk-knowledge "atom-apos-interviews-use-prompting-to-probe-construction-in-progress"))
(generated "kbs/apos-kimun/relations/child_of--atom-apos-interviews-use-prompting-to-probe-construction-in-progress--branch-apos-research-data-collection.md" (mk-relation "atom-apos-interviews-use-prompting-to-probe-construction-in-progress" "branch-apos-research-data-collection"))
(generated "kbs/apos-kimun/knowledge/research/data-collection/atom-apos-research-relies-on-collaborative-triangulation.md" (mk-knowledge "atom-apos-research-relies-on-collaborative-triangulation"))
(generated "kbs/apos-kimun/relations/child_of--atom-apos-research-relies-on-collaborative-triangulation--branch-apos-research-data-collection.md" (mk-relation "atom-apos-research-relies-on-collaborative-triangulation" "branch-apos-research-data-collection"))
(generated "kbs/apos-kimun/knowledge/research/data-collection/atom-apos-research-uses-multiple-data-collection-modes.md" (mk-knowledge "atom-apos-research-uses-multiple-data-collection-modes"))
(generated "kbs/apos-kimun/relations/child_of--atom-apos-research-uses-multiple-data-collection-modes--branch-apos-research-data-collection.md" (mk-relation "atom-apos-research-uses-multiple-data-collection-modes" "branch-apos-research-data-collection"))
(generated "kbs/apos-kimun/knowledge/research/data-collection/atom-interviews-are-the-primary-data-source-in-apos-research.md" (mk-knowledge "atom-interviews-are-the-primary-data-source-in-apos-research"))
(generated "kbs/apos-kimun/relations/child_of--atom-interviews-are-the-primary-data-source-in-apos-research--branch-apos-research-data-collection.md" (mk-relation "atom-interviews-are-the-primary-data-source-in-apos-research" "branch-apos-research-data-collection"))
(generated "kbs/apos-kimun/knowledge/research/paradigm/atom-apos-links-theory-methodology-and-pedagogy-as-a-paradigm.md" (mk-knowledge "atom-apos-links-theory-methodology-and-pedagogy-as-a-paradigm"))
(generated "kbs/apos-kimun/relations/child_of--atom-apos-links-theory-methodology-and-pedagogy-as-a-paradigm--branch-apos-research-paradigm.md" (mk-relation "atom-apos-links-theory-methodology-and-pedagogy-as-a-paradigm" "branch-apos-research-paradigm"))
(generated "kbs/apos-kimun/knowledge/research/paradigm/atom-theoretical-models-increase-reliability-of-data-analysis.md" (mk-knowledge "atom-theoretical-models-increase-reliability-of-data-analysis"))
(generated "kbs/apos-kimun/relations/child_of--atom-theoretical-models-increase-reliability-of-data-analysis--branch-apos-research-paradigm.md" (mk-relation "atom-theoretical-models-increase-reliability-of-data-analysis" "branch-apos-research-paradigm"))
(generated "kbs/apos-kimun/knowledge/research/research-cycle/atom-research-cycle-centers-on-two-evaluative-questions.md" (mk-knowledge "atom-research-cycle-centers-on-two-evaluative-questions"))
(generated "kbs/apos-kimun/relations/child_of--atom-research-cycle-centers-on-two-evaluative-questions--branch-apos-research-research-cycle.md" (mk-relation "atom-research-cycle-centers-on-two-evaluative-questions" "branch-apos-research-research-cycle"))
(generated "kbs/apos-kimun/knowledge/schema-development/schema-growth/atom-schema-development-in-apos-uses-the-intra-inter-trans-triad.md" (mk-knowledge "atom-schema-development-in-apos-uses-the-intra-inter-trans-triad"))
(generated "kbs/apos-kimun/relations/child_of--atom-schema-development-in-apos-uses-the-intra-inter-trans-triad--branch-apos-schema-development-schema-growth.md" (mk-relation "atom-schema-development-in-apos-uses-the-intra-inter-trans-triad" "branch-apos-schema-development-schema-growth"))
(generated "kbs/apos-kimun/knowledge/schema-development/schema-growth/atom-schemas-can-develop-interact-and-be-thematized.md" (mk-knowledge "atom-schemas-can-develop-interact-and-be-thematized"))
(generated "kbs/apos-kimun/relations/child_of--atom-schemas-can-develop-interact-and-be-thematized--branch-apos-schema-development-schema-growth.md" (mk-relation "atom-schemas-can-develop-interact-and-be-thematized" "branch-apos-schema-development-schema-growth"))
(generated "kbs/apos-kimun/knowledge/schema-development/schema-interaction/atom-schema-coherence-determines-what-falls-within-its-scope.md" (mk-knowledge "atom-schema-coherence-determines-what-falls-within-its-scope"))
(generated "kbs/apos-kimun/relations/child_of--atom-schema-coherence-determines-what-falls-within-its-scope--branch-apos-schema-development-schema-interaction.md" (mk-relation "atom-schema-coherence-determines-what-falls-within-its-scope" "branch-apos-schema-development-schema-interaction"))
(generated "kbs/apos-kimun/knowledge/synthesis/conclusions/atom-annotated-bibliography-materializes-the-breadth-of-apos-research.md" (mk-knowledge "atom-annotated-bibliography-materializes-the-breadth-of-apos-research"))
(generated "kbs/apos-kimun/relations/child_of--atom-annotated-bibliography-materializes-the-breadth-of-apos-research--branch-apos-synthesis-conclusions.md" (mk-relation "atom-annotated-bibliography-materializes-the-breadth-of-apos-research" "branch-apos-synthesis-conclusions"))
(generated "kbs/apos-kimun/knowledge/synthesis/faq/atom-the-book-ends-with-faq-conclusions-and-bibliographic-synthesis.md" (mk-knowledge "atom-the-book-ends-with-faq-conclusions-and-bibliographic-synthesis"))
(generated "kbs/apos-kimun/relations/child_of--atom-the-book-ends-with-faq-conclusions-and-bibliographic-synthesis--branch-apos-synthesis-faq.md" (mk-relation "atom-the-book-ends-with-faq-conclusions-and-bibliographic-synthesis" "branch-apos-synthesis-faq"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-applications-elementary-math.md" (mk-branch "branch-apos-applications-elementary-math"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-applications-elementary-math--branch-apos-applications.md" (mk-relation "branch-apos-applications-elementary-math" "branch-apos-applications"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-core-structures-action.md" (mk-branch "branch-apos-core-structures-action"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-core-structures-action--branch-apos-core-structures.md" (mk-relation "branch-apos-core-structures-action" "branch-apos-core-structures"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-core-structures-object.md" (mk-branch "branch-apos-core-structures-object"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-core-structures-object--branch-apos-core-structures.md" (mk-relation "branch-apos-core-structures-object" "branch-apos-core-structures"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-core-structures-process.md" (mk-branch "branch-apos-core-structures-process"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-core-structures-process--branch-apos-core-structures.md" (mk-relation "branch-apos-core-structures-process" "branch-apos-core-structures"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-core-structures-schema.md" (mk-branch "branch-apos-core-structures-schema"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-core-structures-schema--branch-apos-core-structures.md" (mk-relation "branch-apos-core-structures-schema" "branch-apos-core-structures"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-foundations-constructivism.md" (mk-branch "branch-apos-foundations-constructivism"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-foundations-constructivism--branch-apos-foundations.md" (mk-relation "branch-apos-foundations-constructivism" "branch-apos-foundations"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-foundations-historical-development.md" (mk-branch "branch-apos-foundations-historical-development"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-foundations-historical-development--branch-apos-foundations.md" (mk-relation "branch-apos-foundations-historical-development" "branch-apos-foundations"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-foundations-piaget.md" (mk-branch "branch-apos-foundations-piaget"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-foundations-piaget--branch-apos-foundations.md" (mk-relation "branch-apos-foundations-piaget" "branch-apos-foundations"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-foundations-reflective-abstraction.md" (mk-branch "branch-apos-foundations-reflective-abstraction"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-foundations-reflective-abstraction--branch-apos-foundations.md" (mk-relation "branch-apos-foundations-reflective-abstraction" "branch-apos-foundations"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-foundations-rumec.md" (mk-branch "branch-apos-foundations-rumec"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-foundations-rumec--branch-apos-foundations.md" (mk-relation "branch-apos-foundations-rumec" "branch-apos-foundations"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-genetic-decomposition-definition.md" (mk-branch "branch-apos-genetic-decomposition-definition"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-genetic-decomposition-definition--branch-apos-genetic-decomposition.md" (mk-relation "branch-apos-genetic-decomposition-definition" "branch-apos-genetic-decomposition"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-genetic-decomposition-design.md" (mk-branch "branch-apos-genetic-decomposition-design"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-genetic-decomposition-design--branch-apos-genetic-decomposition.md" (mk-relation "branch-apos-genetic-decomposition-design" "branch-apos-genetic-decomposition"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-genetic-decomposition-non-uniqueness.md" (mk-branch "branch-apos-genetic-decomposition-non-uniqueness"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-genetic-decomposition-non-uniqueness--branch-apos-genetic-decomposition.md" (mk-relation "branch-apos-genetic-decomposition-non-uniqueness" "branch-apos-genetic-decomposition"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-genetic-decomposition-role-in-research.md" (mk-branch "branch-apos-genetic-decomposition-role-in-research"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-genetic-decomposition-role-in-research--branch-apos-genetic-decomposition.md" (mk-relation "branch-apos-genetic-decomposition-role-in-research" "branch-apos-genetic-decomposition"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-genetic-decomposition-role-in-teaching.md" (mk-branch "branch-apos-genetic-decomposition-role-in-teaching"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-genetic-decomposition-role-in-teaching--branch-apos-genetic-decomposition.md" (mk-relation "branch-apos-genetic-decomposition-role-in-teaching" "branch-apos-genetic-decomposition"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-mathematical-domains-functions.md" (mk-branch "branch-apos-mathematical-domains-functions"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-mathematical-domains-functions--branch-apos-mathematical-domains.md" (mk-relation "branch-apos-mathematical-domains-functions" "branch-apos-mathematical-domains"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-mathematical-domains-groups.md" (mk-branch "branch-apos-mathematical-domains-groups"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-mathematical-domains-groups--branch-apos-mathematical-domains.md" (mk-relation "branch-apos-mathematical-domains-groups" "branch-apos-mathematical-domains"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-mathematical-domains-induction.md" (mk-branch "branch-apos-mathematical-domains-induction"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-mathematical-domains-induction--branch-apos-mathematical-domains.md" (mk-relation "branch-apos-mathematical-domains-induction" "branch-apos-mathematical-domains"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-mathematical-domains-infinity.md" (mk-branch "branch-apos-mathematical-domains-infinity"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-mathematical-domains-infinity--branch-apos-mathematical-domains.md" (mk-relation "branch-apos-mathematical-domains-infinity" "branch-apos-mathematical-domains"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-mathematical-domains-linear-homogeneous-equations.md" (mk-branch "branch-apos-mathematical-domains-linear-homogeneous-equations"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-mathematical-domains-linear-homogeneous-equations--branch-apos-mathematical-domains.md" (mk-relation "branch-apos-mathematical-domains-linear-homogeneous-equations" "branch-apos-mathematical-domains"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-mathematical-domains-repeating-decimals.md" (mk-branch "branch-apos-mathematical-domains-repeating-decimals"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-mathematical-domains-repeating-decimals--branch-apos-mathematical-domains.md" (mk-relation "branch-apos-mathematical-domains-repeating-decimals" "branch-apos-mathematical-domains"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-mathematical-domains-spanning-set-and-span.md" (mk-branch "branch-apos-mathematical-domains-spanning-set-and-span"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-mathematical-domains-spanning-set-and-span--branch-apos-mathematical-domains.md" (mk-relation "branch-apos-mathematical-domains-spanning-set-and-span" "branch-apos-mathematical-domains"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-mechanisms-coordination.md" (mk-branch "branch-apos-mechanisms-coordination"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-mechanisms-coordination--branch-apos-mechanisms.md" (mk-relation "branch-apos-mechanisms-coordination" "branch-apos-mechanisms"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-mechanisms-de-encapsulation.md" (mk-branch "branch-apos-mechanisms-de-encapsulation"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-mechanisms-de-encapsulation--branch-apos-mechanisms.md" (mk-relation "branch-apos-mechanisms-de-encapsulation" "branch-apos-mechanisms"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-mechanisms-encapsulation.md" (mk-branch "branch-apos-mechanisms-encapsulation"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-mechanisms-encapsulation--branch-apos-mechanisms.md" (mk-relation "branch-apos-mechanisms-encapsulation" "branch-apos-mechanisms"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-mechanisms-interiorization.md" (mk-branch "branch-apos-mechanisms-interiorization"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-mechanisms-interiorization--branch-apos-mechanisms.md" (mk-relation "branch-apos-mechanisms-interiorization" "branch-apos-mechanisms"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-mechanisms-levels.md" (mk-branch "branch-apos-mechanisms-levels"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-mechanisms-levels--branch-apos-mechanisms.md" (mk-relation "branch-apos-mechanisms-levels" "branch-apos-mechanisms"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-mechanisms-reversal.md" (mk-branch "branch-apos-mechanisms-reversal"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-mechanisms-reversal--branch-apos-mechanisms.md" (mk-relation "branch-apos-mechanisms-reversal" "branch-apos-mechanisms"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-mechanisms-stages.md" (mk-branch "branch-apos-mechanisms-stages"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-mechanisms-stages--branch-apos-mechanisms.md" (mk-relation "branch-apos-mechanisms-stages" "branch-apos-mechanisms"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-mechanisms-thematization.md" (mk-branch "branch-apos-mechanisms-thematization"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-mechanisms-thematization--branch-apos-mechanisms.md" (mk-relation "branch-apos-mechanisms-thematization" "branch-apos-mechanisms"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-mechanisms-totality.md" (mk-branch "branch-apos-mechanisms-totality"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-mechanisms-totality--branch-apos-mechanisms.md" (mk-relation "branch-apos-mechanisms-totality" "branch-apos-mechanisms"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-pedagogy-ace-cycle.md" (mk-branch "branch-apos-pedagogy-ace-cycle"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-pedagogy-ace-cycle--branch-apos-pedagogy.md" (mk-relation "branch-apos-pedagogy-ace-cycle" "branch-apos-pedagogy"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-pedagogy-activities.md" (mk-branch "branch-apos-pedagogy-activities"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-pedagogy-activities--branch-apos-pedagogy.md" (mk-relation "branch-apos-pedagogy-activities" "branch-apos-pedagogy"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-pedagogy-class-discussion.md" (mk-branch "branch-apos-pedagogy-class-discussion"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-pedagogy-class-discussion--branch-apos-pedagogy.md" (mk-relation "branch-apos-pedagogy-class-discussion" "branch-apos-pedagogy"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-pedagogy-exercises.md" (mk-branch "branch-apos-pedagogy-exercises"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-pedagogy-exercises--branch-apos-pedagogy.md" (mk-relation "branch-apos-pedagogy-exercises" "branch-apos-pedagogy"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-pedagogy-isetl.md" (mk-branch "branch-apos-pedagogy-isetl"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-pedagogy-isetl--branch-apos-pedagogy.md" (mk-relation "branch-apos-pedagogy-isetl" "branch-apos-pedagogy"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-research-data-collection.md" (mk-branch "branch-apos-research-data-collection"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-research-data-collection--branch-apos-research.md" (mk-relation "branch-apos-research-data-collection" "branch-apos-research"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-research-paradigm.md" (mk-branch "branch-apos-research-paradigm"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-research-paradigm--branch-apos-research.md" (mk-relation "branch-apos-research-paradigm" "branch-apos-research"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-research-research-cycle.md" (mk-branch "branch-apos-research-research-cycle"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-research-research-cycle--branch-apos-research.md" (mk-relation "branch-apos-research-research-cycle" "branch-apos-research"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-schema-development-schema-growth.md" (mk-branch "branch-apos-schema-development-schema-growth"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-schema-development-schema-growth--branch-apos-schema-development.md" (mk-relation "branch-apos-schema-development-schema-growth" "branch-apos-schema-development"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-schema-development-schema-interaction.md" (mk-branch "branch-apos-schema-development-schema-interaction"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-schema-development-schema-interaction--branch-apos-schema-development.md" (mk-relation "branch-apos-schema-development-schema-interaction" "branch-apos-schema-development"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-synthesis-conclusions.md" (mk-branch "branch-apos-synthesis-conclusions"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-synthesis-conclusions--branch-apos-synthesis.md" (mk-relation "branch-apos-synthesis-conclusions" "branch-apos-synthesis"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-synthesis-faq.md" (mk-branch "branch-apos-synthesis-faq"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-synthesis-faq--branch-apos-synthesis.md" (mk-relation "branch-apos-synthesis-faq" "branch-apos-synthesis"))
(generated "kbs/apos-kimun/taxonomy/branch-sources-apos-theory-book-authorship.md" (mk-branch "branch-sources-apos-theory-book-authorship"))
(generated "kbs/apos-kimun/relations/child_of--branch-sources-apos-theory-book-authorship--branch-sources-apos-theory-book.md" (mk-relation "branch-sources-apos-theory-book-authorship" "branch-sources-apos-theory-book"))
(generated "kbs/apos-kimun/taxonomy/branch-sources-apos-theory-book-purpose.md" (mk-branch "branch-sources-apos-theory-book-purpose"))
(generated "kbs/apos-kimun/relations/child_of--branch-sources-apos-theory-book-purpose--branch-sources-apos-theory-book.md" (mk-relation "branch-sources-apos-theory-book-purpose" "branch-sources-apos-theory-book"))
(generated "kbs/apos-kimun/taxonomy/branch-sources-apos-theory-book-scope.md" (mk-branch "branch-sources-apos-theory-book-scope"))
(generated "kbs/apos-kimun/relations/child_of--branch-sources-apos-theory-book-scope--branch-sources-apos-theory-book.md" (mk-relation "branch-sources-apos-theory-book-scope" "branch-sources-apos-theory-book"))
(generated "kbs/apos-kimun/taxonomy/branch-sources-apos-theory-book-structure.md" (mk-branch "branch-sources-apos-theory-book-structure"))
(generated "kbs/apos-kimun/relations/child_of--branch-sources-apos-theory-book-structure--branch-sources-apos-theory-book.md" (mk-relation "branch-sources-apos-theory-book-structure" "branch-sources-apos-theory-book"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-applications.md" (mk-branch "branch-apos-applications"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-applications--branch-apos.md" (mk-relation "branch-apos-applications" "branch-apos"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-core-structures.md" (mk-branch "branch-apos-core-structures"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-core-structures--branch-apos.md" (mk-relation "branch-apos-core-structures" "branch-apos"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-foundations.md" (mk-branch "branch-apos-foundations"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-foundations--branch-apos.md" (mk-relation "branch-apos-foundations" "branch-apos"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-genetic-decomposition.md" (mk-branch "branch-apos-genetic-decomposition"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-genetic-decomposition--branch-apos.md" (mk-relation "branch-apos-genetic-decomposition" "branch-apos"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-mathematical-domains.md" (mk-branch "branch-apos-mathematical-domains"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-mathematical-domains--branch-apos.md" (mk-relation "branch-apos-mathematical-domains" "branch-apos"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-mechanisms.md" (mk-branch "branch-apos-mechanisms"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-mechanisms--branch-apos.md" (mk-relation "branch-apos-mechanisms" "branch-apos"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-pedagogy.md" (mk-branch "branch-apos-pedagogy"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-pedagogy--branch-apos.md" (mk-relation "branch-apos-pedagogy" "branch-apos"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-research.md" (mk-branch "branch-apos-research"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-research--branch-apos.md" (mk-relation "branch-apos-research" "branch-apos"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-schema-development.md" (mk-branch "branch-apos-schema-development"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-schema-development--branch-apos.md" (mk-relation "branch-apos-schema-development" "branch-apos"))
(generated "kbs/apos-kimun/taxonomy/branch-apos-synthesis.md" (mk-branch "branch-apos-synthesis"))
(generated "kbs/apos-kimun/relations/child_of--branch-apos-synthesis--branch-apos.md" (mk-relation "branch-apos-synthesis" "branch-apos"))
(generated "kbs/apos-kimun/taxonomy/branch-apos.md" (mk-branch "branch-apos"))
(generated "kbs/apos-kimun/taxonomy/branch-sources-apos-theory-book.md" (mk-branch "branch-sources-apos-theory-book"))
(generated "kbs/apos-kimun/sources/apos-theory-book/authorship/atom-apos-book-derives-from-collaborative-authorship.md" (mk-knowledge "atom-apos-book-derives-from-collaborative-authorship"))
(generated "kbs/apos-kimun/relations/child_of--atom-apos-book-derives-from-collaborative-authorship--branch-sources-apos-theory-book-authorship.md" (mk-relation "atom-apos-book-derives-from-collaborative-authorship" "branch-sources-apos-theory-book-authorship"))
(generated "kbs/apos-kimun/sources/apos-theory-book/purpose/atom-apos-book-presents-framework-for-research-and-curriculum-development.md" (mk-knowledge "atom-apos-book-presents-framework-for-research-and-curriculum-development"))
(generated "kbs/apos-kimun/relations/child_of--atom-apos-book-presents-framework-for-research-and-curriculum-development--branch-sources-apos-theory-book-purpose.md" (mk-relation "atom-apos-book-presents-framework-for-research-and-curriculum-development" "branch-sources-apos-theory-book-purpose"))
(generated "kbs/apos-kimun/sources/apos-theory-book/scope/atom-apos-book-is-not-the-last-word-on-apos.md" (mk-knowledge "atom-apos-book-is-not-the-last-word-on-apos"))
(generated "kbs/apos-kimun/relations/child_of--atom-apos-book-is-not-the-last-word-on-apos--branch-sources-apos-theory-book-scope.md" (mk-relation "atom-apos-book-is-not-the-last-word-on-apos" "branch-sources-apos-theory-book-scope"))
(generated "kbs/apos-kimun/sources/apos-theory-book/scope/atom-apos-book-targets-researchers-teachers-and-graduate-students.md" (mk-knowledge "atom-apos-book-targets-researchers-teachers-and-graduate-students"))
(generated "kbs/apos-kimun/relations/child_of--atom-apos-book-targets-researchers-teachers-and-graduate-students--branch-sources-apos-theory-book-scope.md" (mk-relation "atom-apos-book-targets-researchers-teachers-and-graduate-students" "branch-sources-apos-theory-book-scope"))
(generated "kbs/apos-kimun/sources/apos-theory-book/structure/atom-apos-book-is-structured-around-theory-research-pedagogy-and-synthesis.md" (mk-knowledge "atom-apos-book-is-structured-around-theory-research-pedagogy-and-synthesis"))
(generated "kbs/apos-kimun/relations/child_of--atom-apos-book-is-structured-around-theory-research-pedagogy-and-synthesis--branch-sources-apos-theory-book-structure.md" (mk-relation "atom-apos-book-is-structured-around-theory-research-pedagogy-and-synthesis" "branch-sources-apos-theory-book-structure"))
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
