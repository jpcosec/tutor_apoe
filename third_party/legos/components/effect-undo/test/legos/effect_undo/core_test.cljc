(ns legos.effect-undo.core-test
  "Completion tests del lego effect-undo (capa delgada sobre `revert!` de Kimun, K1)
   sobre un proyecto temporal con git y un mundo Kimun."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [legos.effect-undo.interface :as effect-undo]
            [legos.fs-delete.interface :as fs-delete]
            [legos.fs-edit.interface :as fs-edit]
            [legos.fs-read.interface :as fs-read]
            [legos.fs-write.interface :as fs-write]
            [legos.kit.interface :as kit]
            [legos.knowledge-write.interface :as knowledge-write]
            [legos.world.interface :as world]))

(def ^:private files
  {".gitignore" "ignorado.txt\n"
   "ignorado.txt" "no\n"
   "a.clj" "(defn uno [] 1)\n(defn dos [] 2)\n(def x 3)\n"
   "a.txt" "uno\n"
   "grande.txt" (str/join "\n" (map #(str "l" %) (range 1 3001)))
   "README.md" "# Titulo\n\ncuerpo\n"})

(defn- err [f] (try (f) nil (catch clojure.lang.ExceptionInfo e (assoc (ex-data e) :message (ex-message e)))))

(defn- slurp-in [dir p] (slurp (str (fs/path dir p))))

(defn- status [dir] (str/trim (:out (process/shell {:out :string :err :string :dir dir} "git" "status" "--porcelain"))))

(deftest writes-are-undone-last-in-first-out
  (kit/with-tmp-project files
    (fn [dir ctx]
      (fs-write/execute ctx {"path" "n.txt" "content" "1\n"})
      (fs-read/execute ctx {"path" "a.clj"})
      (fs-edit/execute ctx {"path" "a.clj" "edits" [{"old" "(def x 3)" "new" "(def x 4)"}]})
      (fs-read/execute ctx {"path" "README.md"})
      (fs-delete/execute ctx {"path" "README.md"})
      (is (not (fs/exists? (fs/path dir "README.md"))))
      (let [ids (mapv :id @(:activity-sink ctx))
            r (effect-undo/execute ctx {"execution" "run-fs"})]
        (is (= 3 (count ids)))
        (is (= (vec (reverse ids)) (get r "undone")) "last in, first out")
        (is (= "reverted" (get r "status"))))
      (is (= "# Titulo\n\ncuerpo\n" (slurp-in dir "README.md")))
      (is (str/includes? (slurp-in dir "a.clj") "(def x 3)"))
      (is (not (fs/exists? (fs/path dir "n.txt"))))
      (testing "undo de una actividad concreta con conflicto: no escribe nada y trae el diff"
        (let [w (fs-write/execute ctx {"path" "m.txt" "content" "1\n"})]
          (spit (str (fs/path dir "m.txt")) "otro\n")
          (let [e (err #(effect-undo/execute ctx {"effect" (get w "effect")}))]
            (is (= :write/conflict (:type e)))
            (is (str/includes? (str (:diff (first (:conflicts e)))) "otro"))
            (is (= "otro\n" (slurp-in dir "m.txt")))))))))

(deftest create-then-undo-removes-the-file-and-its-empty-dirs
  (kit/with-tmp-project files
    (fn [dir ctx]
      (fs-write/execute ctx {"path" "nuevo/hondo/b.txt" "content" "hola\n"})
      (is (= "hola\n" (slurp-in dir "nuevo/hondo/b.txt")))
      (effect-undo/execute ctx {"execution" "run-fs"})
      (is (not (fs/exists? (fs/path dir "nuevo"))) "Kimun borra los directorios que quedaron vacios"))))

(deftest the-undo-is-an-activity-and-can-be-undone
  (kit/with-tmp-project files
    (fn [dir ctx]
      (fs-read/execute ctx {"path" "a.txt"})
      (let [w (fs-write/execute ctx {"path" "a.txt" "content" "dos\n"})
            u (effect-undo/execute ctx {"effect" (get w "effect")})]
        (is (= "uno\n" (slurp-in dir "a.txt")))
        (is (= [(get w "effect")] (get u "undone")))
        (testing "el revert queda anotado en el turno y se puede deshacer (rehacer)"
          (let [revert (last @(:activity-sink ctx))]
            (is (= :revert (:op revert)))
            (is (= [(get w "effect")] (:reverts revert)))
            (effect-undo/execute ctx {"effect" (:id revert)})
            (is (= "dos\n" (slurp-in dir "a.txt")))))))))

(deftest delete-then-undo-restores
  (kit/with-tmp-project files
    (fn [dir ctx]
      (fs-read/execute ctx {"path" "a.txt"})
      (let [d (fs-delete/execute ctx {"path" "a.txt"})]
        (is (not (fs/exists? (fs/path dir "a.txt"))))
        (effect-undo/execute ctx {"effect" (get d "effect")})
        (is (= "uno\n" (slurp-in dir "a.txt")))))))

(deftest undoing-twice-answers-already-reverted-without-writing
  (kit/with-tmp-project files
    (fn [dir ctx]
      (fs-write/execute ctx {"path" "n.txt" "content" "1\n"})
      (is (= 1 (count (get (effect-undo/execute ctx {"execution" "run-fs"}) "undone"))))
      (let [n (count @(:activity-sink ctx))
            r (effect-undo/execute ctx {"execution" "run-fs"})]
        (is (= "already-reverted" (get r "status")))
        (is (= [] (get r "undone")))
        (is (= n (count @(:activity-sink ctx))) "nothing new was recorded")
        (is (not (fs/exists? (fs/path dir "n.txt"))))))))

(deftest writes-outside-the-root-are-undone-too
  (kit/with-tmp-project files
    (fn [_ ctx]
      (let [out (str (fs/create-temp-dir {:prefix "legos-out-"}))
            p (str out "/x.txt")]
        (try
          (let [w (fs-write/execute ctx {"path" p "content" "fuera\n"})]
            (is (= "fuera\n" (slurp p)))
            (effect-undo/execute ctx {"effect" (get w "effect")})
            (is (not (fs/exists? p))))
          (finally (fs/delete-tree out)))))))

(deftest an-unknown-activity-id-is-an-error
  (kit/with-tmp-project files
    (fn [_ ctx]
      (is (= :write/not-found (:type (err #(effect-undo/execute ctx {"effect" "no-existe"}))))))))

(deftest git-status-is-as-it-was-after-the-undo
  (kit/with-tmp-project files
    (fn [dir ctx]
      (let [before (status dir)]
        (fs-write/execute ctx {"path" "nuevo/b.txt" "content" "hola\n"})
        (fs-read/execute ctx {"path" "README.md"})
        (fs-edit/execute ctx {"path" "README.md" "edits" [{"old" "cuerpo" "new" "otro"}]})
        (is (not= before (status dir)))
        (effect-undo/execute ctx {"execution" "run-fs"})
        (is (= before (status dir)))))))

(defn- has-purpose? [w]
  (boolean (some (fn [p] (and (= "legos.onto/purpose" (:r p))
                              (= "piece.x" (get-in p [:a :term]))))
                 (:propositions (world/db w)))))

(deftest knowledge-assert-of-the-turn-is-persisted-and-reverted-by-undoing-the-turn
  (kit/with-tmp-project files
    (fn [dir ctx]
      (let [w (:world ctx)
            before (status dir)]
        (knowledge-write/execute ctx {:target {:r "legos.onto/purpose" :a "piece.x" :b "probar"}})
        (testing "it is a declaration on disk and survives reload!"
          (is (has-purpose? w))
          (is (str/includes? (slurp (str dir "/kimun/legos/runtime.clj")) "piece.x"))
          (world/reload! w)
          (is (has-purpose? w)))
        (fs-write/execute ctx {"path" "n.txt" "content" "1\n"})
        (effect-undo/execute ctx {"execution" "run-fs"})
        (testing "undoing the turn removes it and leaves git as it was"
          (is (not (has-purpose? w)))
          (is (not (fs/exists? (str dir "/kimun/legos/runtime.clj"))))
          (is (= before (status dir))))))))

(deftest knowledge-assert-can-be-undone-alone-by-its-activity
  (kit/with-tmp-project files
    (fn [_ ctx]
      (let [w (:world ctx)]
        (knowledge-write/execute ctx {:target {:r "legos.onto/purpose" :a "piece.x" :b "probar"}})
        (is (has-purpose? w))
        (effect-undo/execute ctx {"effect" (:id (first @(:activity-sink ctx)))})
        (is (not (has-purpose? w)))))))
