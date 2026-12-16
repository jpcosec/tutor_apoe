(ns legos.decl.jev-choose
  "Declaracion del lego piece.jev-choose: lo que promete, sus puertos, su efecto, de que es
  implementacion y como se comprueba. Su SelfDoc y su codigo viajan en esta
  misma carpeta de componente; la definicion de lo que es un lego es `legos.onto`."
  {:how :declared :by "legos"}
  (:require [vocab.rdf :as rdf]
            [legos.onto :refer [promises port port-direction port-name port-type effect
                                 implements completion-test has-self
                                 datatype-name datatype-field field-name field-type field-required why-any]]))

(rdf/type piece.jev-choose legos.onto/Piece)
(promises piece.jev-choose "jev.choose")
(implements piece.jev-choose "component:jev-choose")
(has-self piece.jev-choose "piece.jev-choose.self.md")
(completion-test piece.jev-choose "legos.jev-choose.core-test/chooses-with-the-ctx-jev-fn")
(effect piece.jev-choose "none")

(rdf/type piece.jev-choose.in.policy legos.onto/Port)
(port piece.jev-choose piece.jev-choose.in.policy)
(port-direction piece.jev-choose.in.policy "in")
(port-name piece.jev-choose.in.policy "policy")
(port-type piece.jev-choose.in.policy legos.onto/any)
(rdf/type piece.jev-choose.in.decision legos.onto/Port)
(port piece.jev-choose piece.jev-choose.in.decision)
(port-direction piece.jev-choose.in.decision "in")
(port-name piece.jev-choose.in.decision "decision")
(port-type piece.jev-choose.in.decision legos.onto/any)
(rdf/type piece.jev-choose.out.result legos.onto/Port)
(port piece.jev-choose piece.jev-choose.out.result)
(port-direction piece.jev-choose.out.result "out")
(port-name piece.jev-choose.out.result "result")
(port-type piece.jev-choose.out.result type.jev-result)
(why-any piece.jev-choose.in.policy "the policy is built by the host from the declared Jev policy: its alternatives, rubric or criteria depend on its type")
(why-any piece.jev-choose.in.decision "it is the decision under gate, a decision map or a proposition, whatever the gate is asked about")

;; Types declarados (PLAN 24)
(rdf/type type.jev-result legos.onto/DataType)
(datatype-name type.jev-result "jev-result")
(rdf/type type.jev-result.accepted legos.onto/Field)
(datatype-field type.jev-result type.jev-result.accepted)
(field-name type.jev-result.accepted "accepted")
(field-type type.jev-result.accepted legos.onto/boolean)
(field-required type.jev-result.accepted "true")
(rdf/type type.jev-result.certainty legos.onto/Field)
(datatype-field type.jev-result type.jev-result.certainty)
(field-name type.jev-result.certainty "certainty")
(field-type type.jev-result.certainty legos.onto/number)
(field-required type.jev-result.certainty "false")
(rdf/type type.jev-result.confidence legos.onto/Field)
(datatype-field type.jev-result type.jev-result.confidence)
(field-name type.jev-result.confidence "confidence")
(field-type type.jev-result.confidence legos.onto/number)
(field-required type.jev-result.confidence "false")
(rdf/type type.jev-result.model legos.onto/Field)
(datatype-field type.jev-result type.jev-result.model)
(field-name type.jev-result.model "model")
(field-type type.jev-result.model legos.onto/string)
(field-required type.jev-result.model "false")
