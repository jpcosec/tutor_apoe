(ns legos.records.core-test
  "Records EDN: guardar, listar y cargar ejecuciones por id."
  (:require [babashka.fs :as fs]
            [clojure.test :refer [deftest is use-fixtures]]
            [legos.records.core :as records]))

(def ^:dynamic *dir* nil)

(defn- with-tmp [f]
  (let [dir (str (fs/create-temp-dir {:prefix "legos-records-"}))]
    (binding [*dir* dir]
      (try (f) (finally (fs/delete-tree dir))))))

(use-fixtures :each with-tmp)

(deftest save-list-load-roundtrip
  (records/save-record! *dir* {:execution-id "run-1" :status :success :agent "agent.zero"})
  (records/save-record! *dir* {:execution-id "run-2" :status :failed :agent "agent.zero.sexpr"})
  (is (= [{:execution-id "run-1" :status :success :agent "agent.zero"}
          {:execution-id "run-2" :status :failed :agent "agent.zero.sexpr"}]
         (records/list-records *dir*)))
  (is (= :success (:status (records/load-record *dir* "run-1"))))
  (is (nil? (records/load-record *dir* "nope"))))

(deftest record-requires-execution-id
  (is (= :legos.records/missing-id
         (try (records/save-record! *dir* {:status :success})
              (catch #?(:clj clojure.lang.ExceptionInfo :cljs js/Error) e
                (:type (ex-data e)))))))
