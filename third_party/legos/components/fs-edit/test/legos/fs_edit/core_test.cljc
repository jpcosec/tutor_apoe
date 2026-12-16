(ns legos.fs-edit.core-test
  "Completion tests del lego fs-edit sobre un proyecto temporal con git y un mundo Kimun."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [legos.effect-undo.interface :as effect-undo]
            [legos.fs-edit.edit :as edit]
            [legos.fs-edit.interface :as fs-edit]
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

(deftest needs-a-fresh-read
  (kit/with-tmp-project files
    (fn [_ ctx]
      (is (= :legos.fs/read-first
             (:type (err #(fs-edit/execute ctx {"path" "a.clj" "edits" [{"old" "x" "new" "y"}]}))))))))

(deftest returns-a-diff-and-works-outside-the-root
  (kit/with-tmp-project files
    (fn [_ ctx]
      (let [out (str (fs/create-temp-dir {:prefix "legos-out-"}))
            p (str out "/f.txt")]
        (try
          (fs-write/execute ctx {"path" p "content" "hola mundo\n"})
          (fs-read/execute ctx {"path" p})
          (let [r (fs-edit/execute ctx {"path" p "edits" [{"old" "mundo" "new" "lego"}]})]
            (is (str/includes? (get r "diff") "+lego"))
            (is (= "hola lego\n" (slurp p))))
          (effect-undo/execute ctx {"execution" "run-fs"})
          (is (not (fs/exists? p)))
          (finally (fs/delete-tree out)))))))

;; --- tabla de casos: el motor es `edit-file!` de Kimun (K3), a traves de la pieza ----

(defn- ed
  "Writes `orig` at t.txt of a fresh project, reads it and edits it with `edits`;
   `{:out outputs :text final-text}` or `{:err {:type :message}}`."
  [orig edits & [extra]]
  (let [res (atom nil)]
    (kit/with-tmp-project (assoc files "t.txt" orig)
      (fn [dir ctx]
        (fs-read/execute ctx {"path" "t.txt"})
        (reset! res (try (let [out (fs-edit/execute ctx (merge {"path" "t.txt" "edits" edits} extra))]
                           {:out out :text (slurp (str dir "/t.txt"))})
                         (catch clojure.lang.ExceptionInfo e
                           {:err (assoc (ex-data e) :message (ex-message e))})))))
    @res))

(deftest edit-matching-table
  (testing "exacto"
    (let [r (ed "a\nb\nc\n" [{"old" "b" "new" "B"}])]
      (is (= "a\nB\nc\n" (:text r)))
      (is (= ["exact"] (get-in r [:out "matchers"])))))
  (testing "linea recortada"
    (let [r (ed "a\n    foo(1)\n    x\nb\n" [{"old" "foo(1)\nx" "new" "Z"}])]
      (is (= ["line-trimmed"] (get-in r [:out "matchers"])))))
  (testing "espacios normalizados"
    (let [r (ed "a\n(f   a    b)\nc\n" [{"old" "(f a b)" "new" "(g)"}])]
      (is (= "a\n(g)\nc\n" (:text r)))
      (is (= ["whitespace-normalized"] (get-in r [:out "matchers"])))))
  (testing "indentacion flexible"
    (is (= "if x:\nz\n" (:text (ed "if x:\n        a\n          b\n" [{"old" "a\n  b" "new" "z"}])))))
  (testing "comillas tipograficas"
    (is (= "dijo \"adios\"\n" (:text (ed "dijo \u201Chola\u201D\n" [{"old" "\"hola\"" "new" "\"adios\""}])))))
  (testing "ambiguo: falla, nada se escribe, y replace-all lo resuelve"
    (let [r (ed "x\nx\n" [{"old" "x" "new" "y"}])]
      (is (= :edit/ambiguous (get-in r [:err :type])))
      (is (nil? (:text r))))
    (let [r (ed "x\nx\n" [{"old" "x" "new" "y"}] {"replace-all" true})]
      (is (= "y\ny\n" (:text r)))
      (is (= 2 (get-in r [:out "replacements"])))))
  (testing "ausente"
    (is (= :edit/missing (get-in (ed "a\n" [{"old" "zzz" "new" "y"}]) [:err :type]))))
  (testing "solapado"
    (is (= :edit/overlap (get-in (ed "abcdef\n" [{"old" "abc" "new" "1"} {"old" "cde" "new" "2"}]) [:err :type]))))
  (testing "varias ediciones no solapadas contra el original"
    (is (= "1\nb\n3\n" (:text (ed "a\nb\nc\n" [{"old" "a" "new" "1"} {"old" "c" "new" "3"}])))))
  (testing "atomico: si un edit falla no se escribe ninguno"
    (let [r (ed "a\nb\n" [{"old" "a" "new" "1"} {"old" "zzz" "new" "2"}])]
      (is (some? (:err r)))
      (is (nil? (:text r)))))
  (testing "vacio e identico"
    (is (some? (:err (ed "a\n" [{"old" "" "new" "b"}]))))
    (is (some? (:err (ed "a\n" [{"old" "a" "new" "a"}])))))
  (testing "CRLF se conserva"
    (is (= "a\r\nc\r\n" (:text (ed "a\r\nb\r\n" [{"old" "b" "new" "c"}])))))
  (testing "la edicion es una actividad revertible (effect en la salida)"
    (let [r (ed "a\nb\n" [{"old" "b" "new" "B"}])]
      (is (not (str/blank? (get-in r [:out "effect"])))))))

(deftest a-file-changed-after-the-read-is-refused
  (kit/with-tmp-project files
    (fn [dir ctx]
      (fs-read/execute ctx {"path" "a.clj"})
      (spit (str dir "/a.clj") "(def otro 1)\n")
      (is (= :legos.fs/changed-since-read
             (:type (err #(fs-edit/execute ctx {"path" "a.clj" "edits" [{"old" "otro" "new" "y"}]}))))))))

(deftest repair-args-fixes-the-shape-of-the-input
  (is (= [{:old "a" :new "b"}] (:edits (edit/repair-args {"edits" "[{\"old\":\"a\",\"new\":\"b\"}]"}))))
  (is (= [{:old "a" :new "b"}] (:edits (edit/repair-args {"edits" {"old" "a" "new" "b"}}))))
  (is (= [{:old "a" :new "b"}] (:edits (edit/repair-args {"old" "a" "new" "b"}))))
  (is (= [{:old "a" :new "b"}] (:edits (edit/repair-args {"edits" [{"oldText" "a" "newText" "b"}]}))))
  (is (some? (try (edit/repair-args {"edits" "no json"}) nil (catch clojure.lang.ExceptionInfo e e)))))
