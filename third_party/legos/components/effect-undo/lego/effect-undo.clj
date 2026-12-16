(ns legos.decl.effect-undo
  "Declaracion del lego piece.effect-undo: lo que promete, sus puertos, su efecto, de que es
  implementacion y como se comprueba. Su SelfDoc y su codigo viajan en esta
  misma carpeta de componente; la definicion de lo que es un lego es `legos.onto`."
  {:how :declared :by "legos"}
  (:require [vocab.rdf :as rdf]
            [legos.onto :refer [promises port port-direction port-name port-type effect
                                 implements completion-test has-self]]))

(rdf/type piece.effect-undo legos.onto/Piece)
(promises piece.effect-undo "effect.undo")
(implements piece.effect-undo "component:effect-undo")
(has-self piece.effect-undo "piece.effect-undo.self.md")
(completion-test piece.effect-undo "legos.effect-undo.core-test/writes-are-undone-last-in-first-out")
(effect piece.effect-undo "effect/undo")

(rdf/type piece.effect-undo.in.effect legos.onto/Port)
(port piece.effect-undo piece.effect-undo.in.effect)
(port-direction piece.effect-undo.in.effect "in")
(port-name piece.effect-undo.in.effect "effect")
(port-type piece.effect-undo.in.effect legos.onto/string)
(rdf/type piece.effect-undo.in.execution legos.onto/Port)
(port piece.effect-undo piece.effect-undo.in.execution)
(port-direction piece.effect-undo.in.execution "in")
(port-name piece.effect-undo.in.execution "execution")
(port-type piece.effect-undo.in.execution legos.onto/string)
(rdf/type piece.effect-undo.out.undone legos.onto/Port)
(port piece.effect-undo piece.effect-undo.out.undone)
(port-direction piece.effect-undo.out.undone "out")
(port-name piece.effect-undo.out.undone "undone")
(port-type piece.effect-undo.out.undone legos.onto/strings)
(rdf/type piece.effect-undo.out.status legos.onto/Port)
(port piece.effect-undo piece.effect-undo.out.status)
(port-direction piece.effect-undo.out.status "out")
(port-name piece.effect-undo.out.status "status")
(port-type piece.effect-undo.out.status legos.onto/string)
(rdf/type piece.effect-undo.out.already-reverted legos.onto/Port)
(port piece.effect-undo piece.effect-undo.out.already-reverted)
(port-direction piece.effect-undo.out.already-reverted "out")
(port-name piece.effect-undo.out.already-reverted "already-reverted")
(port-type piece.effect-undo.out.already-reverted legos.onto/strings)
