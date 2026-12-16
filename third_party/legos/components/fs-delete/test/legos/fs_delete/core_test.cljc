(ns legos.fs-delete.core-test
  "Completion tests del lego fs-delete sobre un proyecto temporal con git y un mundo Kimun."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [legos.fs-delete.interface :as fs-delete]
            [legos.fs-read.interface :as fs-read]
            [legos.kit.interface :as kit]))

(def ^:private files
  {".gitignore" "ignorado.txt\n"
   "ignorado.txt" "no\n"
   "a.clj" "(defn uno [] 1)\n(defn dos [] 2)\n(def x 3)\n"
   "grande.txt" (str/join "\n" (map #(str "l" %) (range 1 3001)))
   "README.md" "# Titulo\n\ncuerpo\n"})

(defn- err [f] (try (f) nil (catch clojure.lang.ExceptionInfo e (assoc (ex-data e) :message (ex-message e)))))

(deftest deletes-and-leaves-an-effect
  (kit/with-tmp-project files
    (fn [dir ctx]
      (fs-read/execute ctx {"path" "README.md"})
      (let [r (fs-delete/execute ctx {"path" "README.md"})]
        (is (some? (get r "effect")))
        (is (not (fs/exists? (fs/path dir "README.md"))))
        (is (= 1 (count @(:activity-sink ctx))))
        (is (= (get r "effect") (:id (first @(:activity-sink ctx)))))
        (is (= "run-fs" (:group (first @(:activity-sink ctx)))))))))
