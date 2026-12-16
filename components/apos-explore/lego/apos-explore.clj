(ns legos.decl.apos-explore
  "Declaracion de la pieza propia del tutor `piece.apos-explore`: explora la
   base APOS con la busqueda de Kimun filtrada a `apos.onto/KnowledgeAtom`.
   Vive en este repo (el paquete legos.lego/apos-explore de esta carpeta);
   la implementacion es `legos.apos-explore.interface/execute`. La definicion
   de lo que es una pieza es `legos.onto` (legos, como libreria)."
  {:how :declared :by "tutor-apoe"}
  (:require [vocab.rdf :as rdf]
            [legos.onto :refer [promises port port-direction port-name port-type effect
                                 implements completion-test has-self
                                 datatype-name datatype-field datatype-items field-name field-type field-required]]))

(rdf/type piece.apos-explore legos.onto/Piece)
(promises piece.apos-explore "apos.explore")
(implements piece.apos-explore "component:apos-explore")
(has-self piece.apos-explore "piece.apos-explore.self.md")
(completion-test piece.apos-explore "legos.apos-explore.core-test/searches-only-knowledge-atoms")
(effect piece.apos-explore "none")

(rdf/type piece.apos-explore.in.query legos.onto/Port)
(port piece.apos-explore piece.apos-explore.in.query)
(port-direction piece.apos-explore.in.query "in")
(port-name piece.apos-explore.in.query "query")
(port-type piece.apos-explore.in.query legos.onto/string)
(rdf/type piece.apos-explore.in.k legos.onto/Port)
(port piece.apos-explore piece.apos-explore.in.k)
(port-direction piece.apos-explore.in.k "in")
(port-name piece.apos-explore.in.k "k")
(port-type piece.apos-explore.in.k legos.onto/number)
(rdf/type piece.apos-explore.out.hits legos.onto/Port)
(port piece.apos-explore piece.apos-explore.out.hits)
(port-direction piece.apos-explore.out.hits "out")
(port-name piece.apos-explore.out.hits "hits")
(port-type piece.apos-explore.out.hits type.apos-hits)

;; Types declarados: el contrato de salida de la busqueda de Kimun (K6)
(rdf/type type.apos-hit legos.onto/DataType)
(datatype-name type.apos-hit "apos-hit")
(rdf/type type.apos-hit.id legos.onto/Field)
(datatype-field type.apos-hit type.apos-hit.id)
(field-name type.apos-hit.id "id")
(field-type type.apos-hit.id legos.onto/string)
(field-required type.apos-hit.id "true")
(rdf/type type.apos-hit.title legos.onto/Field)
(datatype-field type.apos-hit type.apos-hit.title)
(field-name type.apos-hit.title "title")
(field-type type.apos-hit.title legos.onto/string)
(field-required type.apos-hit.title "true")
(rdf/type type.apos-hit.score legos.onto/Field)
(datatype-field type.apos-hit type.apos-hit.score)
(field-name type.apos-hit.score "score")
(field-type type.apos-hit.score legos.onto/number)
(field-required type.apos-hit.score "true")
(rdf/type type.apos-hit.tags legos.onto/Field)
(datatype-field type.apos-hit type.apos-hit.tags)
(field-name type.apos-hit.tags "tags")
(field-type type.apos-hit.tags legos.onto/array)
(field-required type.apos-hit.tags "true")

(rdf/type type.apos-hits legos.onto/DataType)
(datatype-name type.apos-hits "apos-hits")
(datatype-items type.apos-hits type.apos-hit)
