(ns legos.decl.explain-compose
  "Declaracion del lego piece.explain-compose: lo que promete, sus puertos, su efecto, de que es
  implementacion y como se comprueba. Su SelfDoc y su codigo viajan en esta
  misma carpeta de componente; la definicion de lo que es un lego es `legos.onto`."
  {:how :declared :by "legos"}
  (:require [vocab.rdf :as rdf]
            [legos.onto :refer [promises port port-direction port-name port-type effect
                                 implements completion-test has-self
                                 datatype-name datatype-field field-name field-type field-required]]))

(rdf/type piece.explain-compose legos.onto/Piece)
(promises piece.explain-compose "explain.compose")
(implements piece.explain-compose "component:explain-compose")
(has-self piece.explain-compose "piece.explain-compose.self.md")
(completion-test piece.explain-compose "legos.explain-compose.core-test/joins-texts-and-cites-in-order")
(effect piece.explain-compose "none")

(rdf/type piece.explain-compose.in.sources legos.onto/Port)
(port piece.explain-compose piece.explain-compose.in.sources)
(port-direction piece.explain-compose.in.sources "in")
(port-name piece.explain-compose.in.sources "sources")
(port-type piece.explain-compose.in.sources type.explain-sources)
(rdf/type piece.explain-compose.out.explanation legos.onto/Port)
(port piece.explain-compose piece.explain-compose.out.explanation)
(port-direction piece.explain-compose.out.explanation "out")
(port-name piece.explain-compose.out.explanation "explanation")
(port-type piece.explain-compose.out.explanation type.explanation)

;; Types declarados (PLAN 24)
(rdf/type type.explain-sources legos.onto/DataType)
(datatype-name type.explain-sources "explain-sources")
(rdf/type type.explain-sources.quotes legos.onto/Field)
(datatype-field type.explain-sources type.explain-sources.quotes)
(field-name type.explain-sources.quotes "quotes")
(field-type type.explain-sources.quotes legos.onto/quotes)
(field-required type.explain-sources.quotes "true")

(rdf/type type.explanation legos.onto/DataType)
(datatype-name type.explanation "explanation")
(rdf/type type.explanation.text legos.onto/Field)
(datatype-field type.explanation type.explanation.text)
(field-name type.explanation.text "text")
(field-type type.explanation.text legos.onto/string)
(field-required type.explanation.text "true")
(rdf/type type.explanation.cites legos.onto/Field)
(datatype-field type.explanation type.explanation.cites)
(field-name type.explanation.cites "cites")
(field-type type.explanation.cites legos.onto/strings)
(field-required type.explanation.cites "true")
