(ns legos.fs-write.core-test
  "Completion tests del lego fs-write sobre un proyecto temporal con git y un mundo Kimun."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [legos.fs-read.interface :as fs-read]
            [legos.fs-write.interface :as fs-write]
            [legos.kit.interface :as kit]))

(def ^:private files
  {".gitignore" "ignorado.txt\n"
   "ignorado.txt" "no\n"
   "a.clj" "(defn uno [] 1)\n(defn dos [] 2)\n(def x 3)\n"
   "grande.txt" (str/join "\n" (map #(str "l" %) (range 1 3001)))
   "README.md" "# Titulo\n\ncuerpo\n"})

(defn- err [f] (try (f) nil (catch clojure.lang.ExceptionInfo e (assoc (ex-data e) :message (ex-message e)))))

(defn- kimun-activity [ctx id]
  (first (filter #(= id (:id %)) ((get-in ctx [:world :extra-fns 'activities])))))

(defn- slurp-in [dir p] (slurp (str (fs/path dir p))))

(deftest requires-reading-existing-files
  (kit/with-tmp-project files
    (fn [dir ctx]
      (testing "crear no exige lectura"
        (let [r (fs-write/execute ctx {"path" "sub/nuevo.txt" "content" "hola\n"})]
          (is (true? (get r "created")))
          (is (= "hola\n" (slurp-in dir "sub/nuevo.txt")))))
      (testing "existente sin leer: error"
        (is (= :legos.fs/read-first (:type (err #(fs-write/execute ctx {"path" "a.clj" "content" "x"}))))))
      (testing "leido: se puede, y luego seguir sin releer"
        (fs-read/execute ctx {"path" "a.clj"})
        (fs-write/execute ctx {"path" "a.clj" "content" "(def y 1)\n"})
        (fs-write/execute ctx {"path" "a.clj" "content" "(def y 2)\n"})
        (is (= "(def y 2)\n" (slurp-in dir "a.clj"))))
      (testing "cambiado por otro desde la lectura: error de hash"
        (fs-read/execute ctx {"path" "README.md"})
        (spit (str (fs/path dir "README.md")) "ajeno\n")
        (let [e (err #(fs-write/execute ctx {"path" "README.md" "content" "mio\n"}))]
          (is (= :legos.fs/changed-since-read (:type e)))
          (is (= "ajeno\n" (slurp-in dir "README.md"))))))))

(deftest the-write-goes-through-kimun-with-the-execution-as-group
  (kit/with-tmp-project files
    (fn [dir ctx]
      (let [r (fs-write/execute ctx {"path" "g.txt" "content" "x\n"})
            [act :as sunk] @(:activity-sink ctx)
            {:keys [id group actor]} act]
        (is (= (get r "effect") id) "the effect id is the id of the Kimun activity")
        (is (= "run-fs" group) "group = execution id")
        (is (= "piece.fs-write" actor))
        (is (= 1 (count sunk)) "the turn annotates the :activity of the answer")
        (is (= act (kimun-activity ctx id)) "and it is the one Kimun stored")))))

(deftest writes-outside-the-root-need-a-declared-external-root
  (kit/with-tmp-project files
    (fn [_ ctx]
      (let [out (str (fs/create-temp-dir {:prefix "legos-out-"}))
            p (str out "/x.txt")]
        (try
          (fs-write/execute ctx {"path" p "content" "fuera\n"})
          (is (= "fuera\n" (slurp p)) "tmpdir is declared in :include/external-roots of the test project")
          (is (= 1 (count @(:activity-sink ctx))))
          (let [e (err #(fs-write/execute ctx {"path" "/proc/legos-no-root.txt" "content" "x"}))]
            (is (= :write/outside-roots (:type e)) "an undeclared root is refused by Kimun")
            (is (= 1 (count @(:activity-sink ctx)))))
          (finally (fs/delete-tree out)))))))

(deftest kimun-rejection-leaves-no-effect
  (kit/with-tmp-project files
    (fn [dir ctx]
      (let [e (err #(fs-write/execute ctx {"path" "kimun/roto.clj" "content" "(ns legos.roto (:require [no.existe :as x]))\n(boom"}))]
        (is (some? e))
        (is (not (fs/exists? (fs/path dir "kimun/roto.clj"))))
        (is (empty? @(:activity-sink ctx)))))))
