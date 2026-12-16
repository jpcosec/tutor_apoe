(ns legos.world.sdk-test
  "El SDK de Kimun dentro del mundo: leer, listar y escribir bajo un root
   temporal, con conflicto por `:expected-hash` viejo."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [legos.world.interface :as world]))

(defn- tmp-project []
  (let [dir (str (fs/create-temp-dir {:prefix "legos-world-"}))]
    (process/shell {:out :string :err :string :dir dir} "git" "init" "-q")
    (fs/create-dirs (fs/path dir "kimun"))
    (spit (str (fs/path dir "notes.md")) "# Notas\n\nuno\n")
    dir))

(deftest reads-a-file-of-the-real-project
  (let [w (world/open-world ".")]
    (try
      (let [r (world/read-file w "README.md")]
        (is (= "README.md" (:path r)))
        (is (str/includes? (:content r) "legos")))
      (is (= (str (fs/real-path (fs/absolutize "."))) (world/project-root w)))
      (finally (world/close-world w)))))

(deftest writes-under-a-temp-root-and-detects-stale-hash
  (let [dir (tmp-project)
        w (world/open-world dir)]
    (try
      (testing "lectura y listado"
        (is (= "# Notas\n\nuno\n" (:content (world/read-file w "notes.md")))))
      (testing "escritura nueva devuelve el hash siguiente"
        (let [r (world/write-file! w "notes.md" "# Notas\n\ndos\n")
              h (:content-hash r)]
          (is (:written r))
          (is (string? h))
          (is (= "# Notas\n\ndos\n" (slurp (str (fs/path dir "notes.md")))))
          (testing "un expected-hash viejo da conflicto y no escribe"
            (spit (str (fs/path dir "notes.md")) "# Notas\n\ntres\n")
            (let [e (try (world/write-file! w "notes.md" "# Notas\n\ncuatro\n" {:expected-hash h})
                         nil
                         (catch clojure.lang.ExceptionInfo ex ex))]
              (is (some? e))
              (is (= "tres" (str/trim (last (str/split-lines (slurp (str (fs/path dir "notes.md"))))))))))))
      (testing "los paths se confinan a la raiz"
        (is (thrown? clojure.lang.ExceptionInfo (world/write-file! w "../fuera.txt" "x"))))
      (finally (world/close-world w)
               (fs/delete-tree dir)))))
