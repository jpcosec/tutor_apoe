(ns legos.fs-read.core-test
  "Completion tests del lego fs-read sobre un proyecto temporal con git y un mundo Kimun."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [legos.fs-read.interface :as fs-read]
            [legos.kit.interface :as kit]))

(def ^:private files
  {".gitignore" "ignorado.txt\n"
   "ignorado.txt" "no\n"
   "a.clj" "(defn uno [] 1)\n(defn dos [] 2)\n(def x 3)\n"
   "grande.txt" (str/join "\n" (map #(str "l" %) (range 1 3001)))
   "README.md" "# Titulo\n\ncuerpo\n"})

(defn- err [f] (try (f) nil (catch clojure.lang.ExceptionInfo e (assoc (ex-data e) :message (ex-message e)))))

(deftest reads-numbers-lines-and-paginates
  (kit/with-tmp-project files
    (fn [_ ctx]
      (let [r (fs-read/execute ctx {"path" "README.md"})]
        (is (= "1: # Titulo\n2: \n3: cuerpo" (get r "content")))
        (is (= 3 (get r "total")))
        (is (= 64 (count (get r "hash")))))
      (let [r (fs-read/execute ctx {"path" "grande.txt"})]
        (is (= [1 2000] (get r "lines")))
        (is (= 3000 (get r "total")))
        (is (str/includes? (get-in r ["truncated" :next]) "offset=2001")))
      (let [r (fs-read/execute ctx {"path" "grande.txt" "offset" 2001 "limit" 5})]
        (is (str/starts-with? (get r "content") "2001: l2001"))
        (is (= [2001 2005] (get r "lines")))))))

(deftest read-errors-are-actionable
  (kit/with-tmp-project files
    (fn [dir ctx]
      (let [e (err #(fs-read/execute ctx {"path" "READM.md"}))]
        (is (= :legos.fs/not-found (:type e)))
        (is (= ["README.md"] (:similar e)))
        (is (str/includes? (:message e) "Did you mean: README.md")))
      (is (= "kimun/" (some #{"kimun/"} (str/split-lines (get (fs-read/execute ctx {"path" "."}) "content")))))
      (fs/write-bytes (str (fs/path dir "bin.dat")) (byte-array [0 1 2 3]))
      (is (= :legos.fs/binary (:type (err #(fs-read/execute ctx {"path" "bin.dat"}))))))))
