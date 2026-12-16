(ns legos.store.core-test
  "Composer/store: validacion de composiciones (puertos, modelo,
   direccion, unico entrante, ciclos), orden de ejecucion y corrida."
  (:require [clojure.test :refer [deftest is testing]]
            [legos.store.core :as store]))

(def manifests
  {"copy.text" {:id "copy.text" :version "0.1.0"
                :inputs [{:name "text" :model "string" :direction "input"}]
                :outputs [{:name "value" :model "string" :direction "output"}]}
   "text.upper" {:id "text.upper" :version "0.1.0"
                 :inputs [{:name "text" :model "string" :direction "input"}]
                 :outputs [{:name "value" :model "string" :direction "output"}]}
   "count.chars" {:id "count.chars" :version "0.1.0"
                  :inputs [{:name "text" :model "string" :direction "input"}]
                  :outputs [{:name "count" :model "int" :direction "output"}]}})

(defn- inspect [lego _version] (get manifests lego))

(def chain
  {:id "chain" :machine "m"
   :instances [{:name "echo" :lego "copy.text"} {:name "shout" :lego "text.upper"}]
   :connections [{:source "echo" :source-port "value" :target "shout" :target-port "text"}]
   :grants {:read [] :write []}})

(defn- issue-type [f]
  (try (f) nil
       (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
         (:type (ex-data e)))))

(deftest valid-composition-passes
  (is (true? (store/validate-composition chain inspect))))

(deftest validation-failures-are-specific
  (testing "unknown lego"
    (is (= :legos.composition/unknown-lego
           (issue-type #(store/validate-composition
                         (assoc chain :instances [{:name "x" :lego "nope"}]) inspect)))))
  (testing "model mismatch on a connection"
    (is (= :legos.composition/incompatible-ports
           (issue-type #(store/validate-composition
                         (assoc chain
                                :instances [{:name "n" :lego "count.chars"} {:name "s" :lego "text.upper"}]
                                :connections [{:source "n" :source-port "count" :target "s" :target-port "text"}])
                         inspect)))))
  (testing "two incoming edges to the same input port"
    (is (= :legos.composition/duplicate-incoming
           (issue-type #(store/validate-composition
                         (assoc chain :connections [{:source "echo" :source-port "value" :target "shout" :target-port "text"}
                                                    {:source "echo" :source-port "value" :target "shout" :target-port "text"}])
                         inspect)))))
  (testing "a cycle"
    (is (= :legos.composition/cycle
           (issue-type #(store/validate-composition
                         (assoc chain :connections [{:source "echo" :source-port "value" :target "shout" :target-port "text"}
                                                    {:source "shout" :source-port "value" :target "echo" :target-port "text"}])
                         inspect))))))

(deftest run-wires-outputs-through-in-dependency-order
  (let [pieces {"echo" {:inputs [{:name "text" :type "string"}]
                        :outputs [{:name "value" :type "string"}]
                        :execute (fn [_ inputs] {"value" (get inputs "text")})}
                "shout" {:inputs [{:name "text" :type "string"}]
                         :outputs [{:name "value" :type "string"}]
                         :execute (fn [_ inputs] {"value" (clojure.string/upper-case (get inputs "text"))})}}
        out (store/run-composition chain pieces {"echo.text" "hola"})]
    (is (= {"shout.value" "HOLA"} out))))

(deftest missing-boundary-input-fails-closed
  (let [pieces {"echo" {:inputs [{:name "text" :type "string"}]
                        :outputs [{:name "value" :type "string"}]
                        :execute (fn [_ _] {"value" "x"})}
                "shout" {:inputs [{:name "text" :type "string"}]
                         :outputs [{:name "value" :type "string"}]
                         :execute (fn [_ _] {"value" "y"})}}]
    (is (= :legos.composition/missing-input
           (issue-type #(store/run-composition chain pieces {}))))))

(deftest catalog-describe
  (let [registry {"copy.text" {:id "copy.text" :promises #{"copy.text"}
                               :inputs [{:name "text"}] :outputs [{:name "value"}]}}]
    (is (= ["copy.text"] (store/catalog registry)))
    (is (= "copy.text" (:id (store/catalog-describe registry "copy.text"))))
    (is (= :legos.store/unknown-node (issue-type #(store/catalog-describe registry "nope"))))))
