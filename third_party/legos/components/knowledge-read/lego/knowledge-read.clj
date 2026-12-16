(ns legos.decl.knowledge-read
  "Declaracion del lego piece.knowledge-read: lo que promete, sus puertos, su efecto, de que es
  implementacion y como se comprueba. Su SelfDoc y su codigo viajan en esta
  misma carpeta de componente; la definicion de lo que es un lego es `legos.onto`."
  {:how :declared :by "legos"}
  (:require [vocab.rdf :as rdf]
            [legos.onto :refer [promises port port-direction port-name port-type effect
                                 implements completion-test has-self
                                 datatype-name datatype-field field-name field-type field-required]]))

(rdf/type piece.knowledge-read legos.onto/Piece)
(promises piece.knowledge-read "knowledge.read")
(implements piece.knowledge-read "component:knowledge-read")
(has-self piece.knowledge-read "piece.knowledge-read.self.md")
(completion-test piece.knowledge-read "legos.knowledge-read.core-test/reads-propositions-about-a-term")
(effect piece.knowledge-read "none")

(rdf/type piece.knowledge-read.in.target legos.onto/Port)
(port piece.knowledge-read piece.knowledge-read.in.target)
(port-direction piece.knowledge-read.in.target "in")
(port-name piece.knowledge-read.in.target "target")
(port-type piece.knowledge-read.in.target legos.onto/string)
(rdf/type piece.knowledge-read.out.value legos.onto/Port)
(port piece.knowledge-read piece.knowledge-read.out.value)
(port-direction piece.knowledge-read.out.value "out")
(port-name piece.knowledge-read.out.value "value")
(port-type piece.knowledge-read.out.value type.knowledge-value)

;; Types declarados (PLAN 24)
(rdf/type type.knowledge-value legos.onto/DataType)
(datatype-name type.knowledge-value "knowledge-value")
(rdf/type type.knowledge-value.reference legos.onto/Field)
(datatype-field type.knowledge-value type.knowledge-value.reference)
(field-name type.knowledge-value.reference "reference")
(field-type type.knowledge-value.reference legos.onto/string)
(field-required type.knowledge-value.reference "true")
(rdf/type type.knowledge-value.outcome legos.onto/Field)
(datatype-field type.knowledge-value type.knowledge-value.outcome)
(field-name type.knowledge-value.outcome "outcome")
(field-type type.knowledge-value.outcome legos.onto/string)
(field-required type.knowledge-value.outcome "true")
(rdf/type type.knowledge-value.documents legos.onto/Field)
(datatype-field type.knowledge-value type.knowledge-value.documents)
(field-name type.knowledge-value.documents "documents")
(field-type type.knowledge-value.documents legos.onto/propositions)
(field-required type.knowledge-value.documents "false")
