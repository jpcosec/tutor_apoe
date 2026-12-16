(ns legos.output.core-test
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [legos.output.interface :as output]))

(defn- lines [n] (str/join "\n" (map #(str "linea " %) (range 1 (inc n)))))

(deftest truncate-line-cuts-at-500
  (is (= "abc" (output/truncate-line "abc")))
  (let [s (output/truncate-line (apply str (repeat 600 "x")))]
    (is (str/starts-with? s (apply str (repeat 500 "x"))))
    (is (str/includes? s "+100 chars"))))

(deftest within-budget-is-untouched
  (let [r (output/truncate-head (lines 10))]
    (is (false? (:truncated? r)))
    (is (= [1 10] (:shown r)))
    (is (= 10 (:total-lines r)))))

(deftest cuts-by-lines
  (let [r (output/truncate-head (lines 2500))]
    (is (:truncated? r))
    (is (= [1 2000] (:shown r)))
    (is (= 2500 (:total-lines r)))
    (is (= 2000 (count (str/split-lines (:text r)))))))

(deftest cuts-by-bytes
  (let [text (str/join "\n" (repeat 100 (apply str (repeat 900 "a"))))
        r (output/truncate-head text)]
    (is (:truncated? r))
    (is (<= (alength (.getBytes ^String (:text r) "UTF-8")) 50000))
    (is (< (second (:shown r)) 100))))

(deftest long-lines-are-flagged-as-truncation
  (let [r (output/truncate-head (str "ok\n" (apply str (repeat 700 "y"))))]
    (is (:truncated? r))
    (is (:lines-cut? r))
    (is (= [1 2] (:shown r)))))

(deftest overflow-saves-the-full-text-and-names-the-next-call
  (let [dir (str (fs/create-temp-dir {:prefix "legos-out-"}))
        text (lines 2500)]
    (try
      (let [r (output/overflow! text {:dir dir :id "run-x-1"
                                      :next-fn (fn [last-line] (str "Use offset=" (inc last-line) " to continue"))})]
        (is (= [1 2000] (get-in r [:truncated :shown])))
        (is (= 2500 (get-in r [:truncated :total])))
        (is (= "Use offset=2001 to continue" (get-in r [:truncated :next])))
        (is (= text (slurp (get-in r [:truncated :full-path])))))
      (testing "dentro del presupuesto no escribe nada"
        (let [r (output/overflow! "hola" {:dir dir :id "run-x-2"})]
          (is (= {:text "hola"} r))
          (is (not (fs/exists? (fs/path dir "run-x-2.txt"))))))
      (testing "con offset los numeros son los de la fuente"
        (let [r (output/overflow! (lines 2500) {:dir dir :id "run-x-3" :offset 100})]
          (is (= [101 2100] (get-in r [:truncated :shown])))))
      (finally (fs/delete-tree dir)))))
