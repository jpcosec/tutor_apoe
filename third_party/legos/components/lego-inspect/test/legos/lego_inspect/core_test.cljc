(ns legos.lego-inspect.core-test
  "Completion test del lego lego.inspect: de un lego compuesto devuelve sus
   pasos con el porque de cada uno y su reflexion; de uno de codigo, su
   componente; de algo no declarado, un error accionable."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [legos.kit.interface :as kit]
            [legos.lego-encapsulate.render :as render]
            [legos.lego-inspect.interface :as inspect]))

(def ^:private spec
  {:steps [{:step "a" :piece "piece.copy-text" :bindings {"text" {:input "text"}} :why "hands the text over"}]
   :result {"value" {:step "a" :port "value"}}})

(defn- composed-files []
  (let [decl (render/declaration {:id "fx-copy" :capability "fx.copy" :effects #{"none"}
                                  :inputs [{:name "text" :type "string"}] :outputs [{:name "value" :type "string"}]})
        dir "legos/compositions/fx-copy/"]
    (into {"kimun.lock.edn" (str "[{:id legos.lego/copy-text :path \"components/copy-text/lego\"}\n"
                                 " {:id legos.lego/fx-copy :path \"legos/compositions/fx-copy\"}]\n")}
          (concat
           (for [f (fs/glob "components/copy-text" "**" {:hidden true}) :when (fs/regular-file? f)] [(str f) (slurp (str f))])
           [[(str dir "fx-copy.clj") decl]
            [(str dir "pkg.edn") (render/pkg-edn "fx-copy" (render/sha256-of-text decl))]
            [(str dir "piece.fx-copy.self.md") (render/self-doc {:id "fx-copy" :purpose "Copy a text." :parameters [{"name" "text" "type" "string"}]
                                                                 :steps [{"step" "a" "piece" "piece.copy-text" "why" "hands the text over"}]
                                                                 :does-not ["No vale cuando: x"]})]
            [(str dir "steps.edn") (render/steps-edn spec)]
            [(str dir "cases.edn") (render/cases-edn [{:inputs {"text" "hi"} :expect {"value" "hi"}}])]
            [(str dir "reflection.md") "# R\n\n## Necesidad\nreuse: t\n\n## Abstracción\nx\n\n## Evidencia\nr1, r2\n\n## Predicción\np\n"]]))))

(deftest inspect-unfolds-a-composition-with-its-whys
  (kit/with-tmp-project (composed-files)
    (fn [_ ctx]
      (let [r (inspect/execute ctx {"piece" "piece.fx-copy"})]
        (is (= "composition:fx-copy" (get-in r ["declaration" :implements])))
        (is (= ["hands the text over"] (mapv :why (get r "steps"))) "each step with the why that justifies it")
        (is (= "piece.copy-text" (:piece (first (get r "steps")))))
        (is (str/includes? (get r "reflection") "## Necesidad"))
        (is (nil? (get r "component"))))
      (let [r (inspect/execute ctx {"piece" "piece.copy-text"})]
        (is (= "copy-text" (get r "component")) "a code lego names its component")
        (is (= [] (get r "steps"))))
      (let [e (try (inspect/execute ctx {"piece" "piece.nope"}) (catch clojure.lang.ExceptionInfo e e))]
        (is (= :legos.inspect/unknown-piece (:type (ex-data e))))
        (is (str/includes? (ex-message e) "piece.fx-copy") "the error lists what is declared")))))
