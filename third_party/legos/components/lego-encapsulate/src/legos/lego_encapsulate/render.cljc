(ns legos.lego-encapsulate.render
  "Los archivos de la carpeta de un lego compuesto, escritos desde la
   reflexion del agente (PLAN 23): declaracion, Self, Proceso, casos,
   reflexion y paquete. Funciones puras: texto adentro, texto afuera."
  (:require [babashka.fs :as fs]
            [clj-yaml.core :as yaml]
            [clojure.pprint :as pp]
            [clojure.string :as str]
            [legos.kit.interface :as kit]))

(defn- pp-str [x] (str/trimr (with-out-str (binding [pp/*print-right-margin* 100] (pp/pprint x)))))

(defn- type-term
  "The term of a declared type: `legos.onto/<primitive>`, or the term a structured type was declared with."
  [type]
  (if (string? type) (str "legos.onto/" type) (:term type)))

(defn- port-lines [pid dir {:keys [name type why]}]
  (let [t (str "piece." pid "." dir "." name)]
    (cond-> [(str "(rdf/type " t " legos.onto/Port)")
             (str "(port piece." pid " " t ")")
             (str "(port-direction " t " \"" dir "\")")
             (str "(port-name " t " \"" name "\")")
             (str "(port-type " t " " (type-term type) ")")]
      (= "any" type) (conj (str "(why-any " t " " (pr-str (str why)) ")")))))

(defn declaration
  "The `<id>.clj` declaration: Piece, capability, ports, effects, `composition:<id>`, Self and cases."
  [{:keys [id capability inputs outputs effects]}]
  (str/join "\n"
            (concat
             [(str "(ns legos.decl." id)
              (str "  \"Declaracion del lego compuesto piece." id ": su Proceso, su reflexion y sus casos viajan en esta carpeta.\"")
              "  {:how :declared :by \"legos\"}"
              "  (:require [vocab.rdf :as rdf]"
              "            [legos.onto :refer [promises port port-direction port-name port-type effect"
              "                                 implements completion-test has-self why-any]]))"
              ""
              (str "(rdf/type piece." id " legos.onto/Piece)")
              (str "(promises piece." id " " (pr-str capability) ")")
              (str "(implements piece." id " \"composition:" id "\")")
              (str "(has-self piece." id " \"piece." id ".self.md\")")
              (str "(completion-test piece." id " \"cases:" id "\")")]
             (for [e (sort effects)] (str "(effect piece." id " " (pr-str e) ")"))
             [""]
             (mapcat #(port-lines id "in" %) inputs)
             (mapcat #(port-lines id "out" %) outputs)
             [""])))

(defn self-doc
  "The Self document, from the abstraction: purpose, responsibilities (how to invoke it and the `why` of each step) and does_not (where it does not hold)."
  [{:keys [id purpose parameters steps does-not]}]
  (let [fm {:id (str "piece." id)
            :name id
            :purpose purpose
            :responsibilities
            (vec (concat
                  [(str "Invocar con "
                        (if (seq parameters)
                          (str/join ", " (for [{:strs [name type]} parameters] (str name " (" type ")")))
                          "ninguna entrada")
                        ".")]
                  (for [{:strs [step piece why]} steps] (str "Paso " step " (" piece "): " why))))
            :does_not (vec does-not)}]
    (str "---\n" (str/trimr (yaml/generate-string fm :dumper-options {:flow-style :block})) "\n---\n\n# " id "\n\n"
         purpose "\n\nEste lego se encapsuló desde una reflexión del agente: ver `reflection.md`; `lego.inspect` devuelve sus pasos y el porqué de cada uno.\n")))

(defn steps-edn
  "`steps.edn`: the Process with the `why` of each step, in the keyword form `compose` runs."
  [spec]
  (str (pp-str {:steps (:steps spec) :result (:result spec)}) "\n"))

(defn cases-edn [cases] (str (pp-str {:cases (vec cases)}) "\n"))

(defn pkg-edn
  "`pkg.edn` of the package `legos.lego/<id>` whose entry is `<id>.clj` with the given sha256."
  [id sha]
  (str "{:id legos.lego/" id ", :ring 3, :version \"0.1.0\", :requires {legos/onto \"0.1.0\"}, :entry \"" id ".clj\", :sha256 \"" sha "\"}\n"))

(defn lock-with
  "`kimun.lock.edn` text `lock` with the entry of composed lego `id` added at the end."
  [lock id sha]
  (let [body (str/replace (str lock) #"\s*\]\s*$" "")]
    (str body "\n {:id legos.lego/" id " :path \"legos/compositions/" id "\" :sha256 \"" sha "\"}]\n")))

(defn agents-with
  "`kimun/agents.clj` text with `(uses <agent> piece.<id>)` after the agent's last `uses`."
  [text agent-id id]
  (let [lines (str/split-lines text)
        uses-re (re-pattern (str "^\\(uses " (java.util.regex.Pattern/quote agent-id) "\\s"))
        last-uses (last (keep-indexed (fn [i l] (when (re-find uses-re l) i)) lines))
        line (str "(uses " agent-id " piece." id ")")]
    (if last-uses
      (str (str/join "\n" (concat (take (inc last-uses) lines) [line] (drop (inc last-uses) lines))) "\n")
      (str (str/trimr text) "\n\n" line "\n"))))

(defn- bullet-list [xs] (if (seq xs) (str/join "\n" (map #(str "- " %) xs)) "- (ninguno)"))

(defn reflection-md
  "`reflection.md`: need, abstraction, evidence (with the contrast that held) and prediction (declared before running, with its outcome)."
  [{:keys [id need abstraction evidence contrast prediction outcome]}]
  (let [{:strs [purpose parameters invariants steps conditions]} abstraction]
    (str "# Reflexión sobre piece." id "\n\n"
         "## Necesidad\n\n"
         (get need "kind") ": " (get need "task") "\n\n"
         "## Abstracción\n\n"
         "**Qué hace como un todo:** " purpose "\n\n"
         "**Lo que varía (parámetros):**\n"
         (bullet-list (for [{:strs [name type why]} parameters] (str "`" name "` (" type "): " why))) "\n\n"
         "**Lo esencial (invariantes):**\n"
         (bullet-list (for [{:strs [what why at]} invariants]
                        (str what " — " why " (en " (get at "step") "." (or (get at "input") (get at "output")) ")"))) "\n\n"
         "**Cuándo vale:**\n" (bullet-list (get conditions "holds")) "\n\n"
         "**Cuándo no vale:**\n" (bullet-list (get conditions "does_not_hold")) "\n\n"
         "**Pasos y por qué cada uno:**\n"
         (bullet-list (for [{:strs [step piece why]} steps] (str step " `" piece "` — " why))) "\n\n"
         "## Evidencia\n\n"
         "Records citados: " (str/join ", " evidence) "\n\n"
         "Contraste con la evidencia: " (:checks contrast) " comprobaciones (pasos presentes, literales, bindings entre pasos, parámetros, invariantes); ningún hallazgo.\n\n"
         "## Predicción\n\n"
         "Declarada antes de ejecutar, sobre un caso que no está en la evidencia:\n\n"
         "```edn\n" (pp-str prediction) "\n```\n\n"
         "Resultado: " (:status outcome) ". Obtenido: `" (pr-str (:got outcome)) "`\n")))

(defn sha256-of-text [text] (kit/sha256 (.getBytes ^String text "UTF-8")))
