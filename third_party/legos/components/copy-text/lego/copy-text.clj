(ns legos.decl.copy-text
  "Declaracion del lego piece.copy-text: lo que promete, sus puertos, su efecto, de que es
  implementacion y como se comprueba. Su SelfDoc y su codigo viajan en esta
  misma carpeta de componente; la definicion de lo que es un lego es `legos.onto`."
  {:how :declared :by "legos"}
  (:require [vocab.rdf :as rdf]
            [legos.onto :refer [promises port port-direction port-name port-type effect
                                 implements completion-test has-self]]))

(rdf/type piece.copy-text legos.onto/Piece)
(promises piece.copy-text "copy.text")
(implements piece.copy-text "component:copy-text")
(has-self piece.copy-text "piece.copy-text.self.md")
(completion-test piece.copy-text "legos.copy-text.core-test/echoes-text")
(effect piece.copy-text "none")

(rdf/type piece.copy-text.in.text legos.onto/Port)
(port piece.copy-text piece.copy-text.in.text)
(port-direction piece.copy-text.in.text "in")
(port-name piece.copy-text.in.text "text")
(port-type piece.copy-text.in.text legos.onto/string)
(rdf/type piece.copy-text.out.value legos.onto/Port)
(port piece.copy-text piece.copy-text.out.value)
(port-direction piece.copy-text.out.value "out")
(port-name piece.copy-text.out.value "value")
(port-type piece.copy-text.out.value legos.onto/string)
