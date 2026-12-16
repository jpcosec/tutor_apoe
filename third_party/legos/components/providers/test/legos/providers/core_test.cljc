(ns legos.providers.core-test
  "Servicio de providers: catalogo estilo Pi, resolucion de proveedor y
   de secretos (env, auth.json de Pi y referencias shell `!cmd`)."
  (:require [babashka.fs :as fs]
            [cheshire.core :as json]
            [clojure.test :refer [deftest is testing]]
            [legos.providers.core :as providers]))

(deftest catalog-lookup
  (is (= 1000000 (:context-window (providers/model-info :anthropic "claude-sonnet-5"))))
  (is (nil? (providers/model-info :anthropic "nope")))
  (is (= [:anthropic] (providers/providers-for-model "claude-sonnet-5"))))

(deftest provider-resolution
  (is (= :anthropic (providers/resolve-provider "claude-sonnet-5")))
  (is (= :google (providers/resolve-provider "gemini-2.5-flash")))
  (is (= :openrouter (providers/resolve-provider "google/gemini-3.8-flash")))
  (is (= :google (providers/resolve-provider "google/gemini-3.8-flash" {:provider :google})))
  (is (= :legos.providers/unknown-model
         (try (providers/resolve-provider "modelo-raro")
              (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
                (:type (ex-data e)))))))

(deftest cost-estimate
  (is (< 0.001 (providers/estimate-cost :anthropic "claude-sonnet-5" {:input 1000 :output 500})))
  (is (nil? (providers/estimate-cost :anthropic "nope" {:input 1 :output 1}))))

(deftest secret-resolution
  (is (= "literal" (providers/resolve-secret "literal")))
  (is (= (System/getProperty "user.home") (providers/resolve-secret "$HOME")))
  (is (= "hola-secreto" (providers/resolve-secret "!echo hola-secreto"))))

(deftest api-key-from-pi-auth-file
  (let [dir (str (fs/create-temp-dir {:prefix "legos-auth-"}))
        f (fs/path dir "auth.json")]
    (try
      (spit (str f) (json/generate-string {"openrouter" {"key" "sk-or-from-file"}}))
      ;; sin env OPENROUTER_API_KEY en el proceso de test, debe caer al archivo
      (when-not (System/getenv "OPENROUTER_API_KEY")
        (is (= "sk-or-from-file"
               (providers/api-key-for :openrouter {:auth-file (str f)}))))
      (finally (fs/delete-tree dir)))))

(deftest api-key-falls-back-to-dotenv-file
  (when-not (System/getenv "ANTHROPIC_API_KEY")
    (let [dir (str (fs/create-temp-dir {:prefix "legos-envfile-"}))
          f (str (fs/path dir ".env"))]
      (try
        (spit f "OTRA=1\nANTHROPIC_API_KEY=sk-ant-from-dotenv\n")
        (is (= "sk-ant-from-dotenv"
               (providers/api-key-for :anthropic {:env-file f})))
        (finally (fs/delete-tree dir))))))

(deftest deepseek-resolves-and-is-priced
  (is (= :deepseek (providers/resolve-provider "deepseek-flash")))
  (is (= :deepseek (providers/resolve-provider "deepseek-v4-pro")))
  (is (= ["DEEPSEEK_API_KEY"] (get providers/provider-env-keys :deepseek)))
  (is (= 1000000 (providers/context-window :deepseek "deepseek-flash")))
  (is (number? (providers/estimate-cost :deepseek "deepseek-flash" {:input 1000000 :output 0}))))
