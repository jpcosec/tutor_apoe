(ns legos.apos-explore.core-test
  "Completion test de `piece.apos-explore`: sobre un grafo APOS en miniatura,
   la búsqueda devuelve solo átomos (clase `apos.onto/KnowledgeAtom`, con su
   subclase), rankeados, y deja fuera ramas, categorías y piezas."
  (:require [clojure.test :refer [deftest is testing]]
            [legos.apos-explore.interface :as iface]))

(def ^:private db
  {:propositions [{:r "vocab.rdf/type" :a {:term "atom-encapsulation-treats-a-process-as-a-static-entity"} :b {:term "apos.onto/KnowledgeAtom"}}
                  {:r "vocab.dcterms/title" :a {:term "atom-encapsulation-treats-a-process-as-a-static-entity"} :b {:literal "Encapsulación APOS" :lang "es"}}
                  {:r "vocab.rdf/type" :a {:term "atom-action-is-a-core-mental-structure-in-apos"} :b {:term "apos.onto/KnowledgeAtom"}}
                  {:r "vocab.rdf/type" :a {:term "atom-encapsulation-x"} :b {:term "apos.onto/SourceAtom"}}
                  {:r "rdfs/subClassOf" :a {:term "apos.onto/SourceAtom"} :b {:term "apos.onto/KnowledgeAtom"}}
                  {:r "vocab.rdf/type" :a {:term "branch-encapsulation"} :b {:term "apos.onto/BranchNode"}}
                  {:r "vocab.rdf/type" :a {:term "piece.apos-explore"} :b {:term "legos.onto/Piece"}}
                  {:r "apos.onto/tag" :a {:term "atom-encapsulation-treats-a-process-as-a-static-entity"} :b {:literal "topic:encapsulation"}}]})

(deftest searches-only-knowledge-atoms
  (let [out (iface/execute {:db db} {:query "encapsulación" :k 8})
        ids (mapv :id (:hits out))]
    (testing "el contrato de salida lleva la clase filtrada y hits rankeados"
      (is (= "apos.onto/KnowledgeAtom" (:class out)))
      (is (= "encapsulación" (:query out)))
      (is (seq (:hits out)))
      (is (= #{"id" "title" "score" "tags"} (set (map name (keys (first (:hits out))))))))
    (testing "solo átomos: fuera ramas, categorías y piezas"
      (is (not (contains? (set ids) "branch-encapsulation")))
      (is (not (contains? (set ids) "piece.apos-explore"))))
    (testing "el átomo esperado está y con su título declarado"
      (is (contains? (set ids) "atom-encapsulation-treats-a-process-as-a-static-entity"))
      (is (= "Encapsulación APOS"
             (:title (first (filter #(= "atom-encapsulation-treats-a-process-as-a-static-entity" (:id %))
                                    (:hits out))))))))
  (testing "acepta las claves string que entrega el driver (JSON)"
    (is (contains? (set (map :id (:hits (iface/execute {:db db} {"query" "encapsulación" "k" 5}))))
                   "atom-encapsulation-treats-a-process-as-a-static-entity")))
  (testing "sin query no inventa hits"
    (is (= [] (:hits (iface/execute {:db db} {:query "  "})))))
  (testing "k acota"
    (is (= 1 (count (:hits (iface/execute {:db db} {:query "encapsulación" :k 1})))))))
