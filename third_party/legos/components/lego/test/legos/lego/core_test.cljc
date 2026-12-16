(ns legos.lego.core-test
  "La proyeccion del grafo a piezas: el inventario se deriva de las proposiciones."
  (:require [clojure.test :refer [deftest is]]
            [legos.lego.interface :as lego]))

(defn- p [r a b & [file]] (cond-> {:r r :a {:term a} :b b} file (assoc :at {:file file})))

(def db
  {:propositions
   [(p "vocab.rdf/type" "piece.x" {:term "legos.onto/Piece"})
    (p "legos.onto/promises" "piece.x" "x.cap" "locked:legos.lego/x/x.clj")
    (p "legos.onto/implements" "piece.x" "component:x")
    (p "legos.onto/effect" "piece.x" "file/write")
    (p "legos.onto/port" "piece.x" {:term "piece.x.in.a"})
    (p "vocab.rdf/type" "piece.x.in.a" {:term "legos.onto/Port"})
    (p "legos.onto/port-direction" "piece.x.in.a" "in")
    (p "legos.onto/port-name" "piece.x.in.a" "a")
    (p "legos.onto/port-type" "piece.x.in.a" {:term "legos.onto/string"})
    (p "legos.onto/port" "piece.x" {:term "piece.x.out.b"})
    (p "vocab.rdf/type" "piece.x.out.b" {:term "legos.onto/Port"})
    (p "legos.onto/port-direction" "piece.x.out.b" "out")
    (p "legos.onto/port-name" "piece.x.out.b" "b")
    (p "legos.onto/port-type" "piece.x.out.b" {:term "legos.onto/number"})
    (p "legos.onto/datatype-name" "legos.onto/string" "string")
    (p "legos.onto/datatype-name" "legos.onto/number" "number")
    (p "vocab.rdf/type" "not.a.piece" {:term "legos.onto/Agent"})]})

(deftest pieces-are-projected-from-the-graph
  (let [ps (lego/pieces-of db)
        x (get ps "piece.x")]
    (is (= ["piece.x"] (keys ps)) "only terms typed Piece are pieces")
    (is (= "x.cap" (:capability x)))
    (is (= "x" (:component x)))
    (is (= #{"file/write"} (:effects x)))
    (is (= [{:name "a" :type "string"}] (:inputs x)))
    (is (= [{:name "b" :type "number"}] (:outputs x)))))
