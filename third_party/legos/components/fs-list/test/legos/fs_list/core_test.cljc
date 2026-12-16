(ns legos.fs-list.core-test
  "Completion tests del lego fs-list sobre un proyecto temporal con git y un mundo Kimun."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [legos.fs-list.interface :as fs-list]
            [legos.kit.interface :as kit]))

(def ^:private files
  {".gitignore" "ignorado.txt\n"
   "ignorado.txt" "no\n"
   "a.clj" "(defn uno [] 1)\n(defn dos [] 2)\n(def x 3)\n"
   "grande.txt" (str/join "\n" (map #(str "l" %) (range 1 3001)))
   "README.md" "# Titulo\n\ncuerpo\n"})

(defn- err [f] (try (f) nil (catch clojure.lang.ExceptionInfo e (assoc (ex-data e) :message (ex-message e)))))

(deftest lists-respecting-gitignore-and-globs
  (kit/with-tmp-project files
    (fn [_ ctx]
      (let [r (fs-list/execute ctx {})]
        (is (some #{"a.clj"} (get r "entries")))
        (is (some #{"kimun/"} (get r "entries")))
        (is (not (some #{"ignorado.txt"} (get r "entries")))))
      (is (some #{"a.clj"} (get (fs-list/execute ctx {"pattern" "*.clj"}) "entries")))
      (is (not-any? #(str/ends-with? % ".md") (get (fs-list/execute ctx {"pattern" "*.clj"}) "entries")))
      (let [r (fs-list/execute ctx {"limit" 2})]
        (is (= 2 (count (get r "entries"))))
        (is (some? (get r "truncated")))))))
