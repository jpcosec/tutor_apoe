(ns legos.decl.knowledge-write
  "Declaracion del lego piece.knowledge-write: lo que promete, sus puertos, su efecto, de que es
  implementacion y como se comprueba. Su SelfDoc y su codigo viajan en esta
  misma carpeta de componente; la definicion de lo que es un lego es `legos.onto`."
  {:how :declared :by "legos"}
  (:require [vocab.rdf :as rdf]
            [legos.onto :refer [promises port port-direction port-name port-type effect
                                 implements completion-test has-self
                                 datatype-name datatype-field field-name field-type field-required]]))

(rdf/type piece.knowledge-write legos.onto/Piece)
(promises piece.knowledge-write "knowledge.write")
(implements piece.knowledge-write "component:knowledge-write")
(has-self piece.knowledge-write "piece.knowledge-write.self.md")
(completion-test piece.knowledge-write "legos.knowledge-write.core-test/rejects-a-malformed-target")
(effect piece.knowledge-write "knowledge/assert")

(rdf/type piece.knowledge-write.in.target legos.onto/Port)
(port piece.knowledge-write piece.knowledge-write.in.target)
(port-direction piece.knowledge-write.in.target "in")
(port-name piece.knowledge-write.in.target "target")
(port-type piece.knowledge-write.in.target legos.onto/proposition)
(rdf/type piece.knowledge-write.out.value legos.onto/Port)
(port piece.knowledge-write piece.knowledge-write.out.value)
(port-direction piece.knowledge-write.out.value "out")
(port-name piece.knowledge-write.out.value "value")
(port-type piece.knowledge-write.out.value type.write-receipt)

;; Types declarados (PLAN 24)
(rdf/type type.write-receipt legos.onto/DataType)
(datatype-name type.write-receipt "write-receipt")
(rdf/type type.write-receipt.reference legos.onto/Field)
(datatype-field type.write-receipt type.write-receipt.reference)
(field-name type.write-receipt.reference "reference")
(field-type type.write-receipt.reference legos.onto/proposition)
(field-required type.write-receipt.reference "true")
(rdf/type type.write-receipt.outcome legos.onto/Field)
(datatype-field type.write-receipt type.write-receipt.outcome)
(field-name type.write-receipt.outcome "outcome")
(field-type type.write-receipt.outcome legos.onto/string)
(field-required type.write-receipt.outcome "true")
(rdf/type type.write-receipt.propositions legos.onto/Field)
(datatype-field type.write-receipt type.write-receipt.propositions)
(field-name type.write-receipt.propositions "propositions")
(field-type type.write-receipt.propositions legos.onto/number)
(field-required type.write-receipt.propositions "true")
