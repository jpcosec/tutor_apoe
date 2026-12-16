(ns legos.fs-grep.core-test
  "Completion tests del lego fs-grep sobre un proyecto temporal con git y un mundo Kimun."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [legos.fs-grep.interface :as fs-grep]
            [legos.kit.interface :as kit]))

(def ^:private files
  {".gitignore" "ignorado.txt\n"
   "ignorado.txt" "no\n"
   "a.clj" "(defn uno [] 1)\n(defn dos [] 2)\n(def x 3)\n"
   "grande.txt" (str/join "\n" (map #(str "l" %) (range 1 3001)))
   "README.md" "# Titulo\n\ncuerpo\n"})

(defn- err [f] (try (f) nil (catch clojure.lang.ExceptionInfo e (assoc (ex-data e) :message (ex-message e)))))

(deftest counts-and-limits-matches
  (kit/with-tmp-project files
    (fn [_ ctx]
      (let [r (fs-grep/execute ctx {"pattern" "defn" "path" "a.clj"})]
        (is (= 2 (get r "count")))
        (is (= {:path "a.clj" :line 1 :text "(defn uno [] 1)"} (first (get r "matches")))))
      (is (= 1 (get (fs-grep/execute ctx {"pattern" "DEFN" "path" "a.clj" "limit" 1 "ignore-case" true}) "count")))
      (is (some? (get (fs-grep/execute ctx {"pattern" "defn" "path" "a.clj" "limit" 1}) "truncated")))
      (is (= 0 (get (fs-grep/execute ctx {"pattern" "nada-aqui" "path" "a.clj"}) "count"))))))

(deftest respects-gitignore-glob-and-context
  (kit/with-tmp-project files
    (fn [_ ctx]
      (is (= 0 (get (fs-grep/execute ctx {"pattern" "no"  "literal" true "glob" "ignorado.txt"}) "count"))
          "un archivo ignorado por git no se busca")
      (let [r (fs-grep/execute ctx {"pattern" "dos" "glob" "*.clj" "context" 1})
            m (first (get r "matches"))]
        (is (= "a.clj" (:path m)))
        (is (= ["(defn uno [] 1)"] (:before m)))
        (is (= ["(def x 3)"] (:after m)))))))
