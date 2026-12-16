(ns legos.decl.fs-delete
  "Declaracion del lego piece.fs-delete: lo que promete, sus puertos, su efecto, de que es
  implementacion y como se comprueba. Su SelfDoc y su codigo viajan en esta
  misma carpeta de componente; la definicion de lo que es un lego es `legos.onto`."
  {:how :declared :by "legos"}
  (:require [vocab.rdf :as rdf]
            [legos.onto :refer [promises port port-direction port-name port-type effect
                                 implements completion-test has-self]]))

(rdf/type piece.fs-delete legos.onto/Piece)
(promises piece.fs-delete "fs.delete")
(implements piece.fs-delete "component:fs-delete")
(has-self piece.fs-delete "piece.fs-delete.self.md")
(completion-test piece.fs-delete "legos.fs-delete.core-test/deletes-and-leaves-an-effect")
(effect piece.fs-delete "file/delete")

(rdf/type piece.fs-delete.in.path legos.onto/Port)
(port piece.fs-delete piece.fs-delete.in.path)
(port-direction piece.fs-delete.in.path "in")
(port-name piece.fs-delete.in.path "path")
(port-type piece.fs-delete.in.path legos.onto/string)
(rdf/type piece.fs-delete.out.path legos.onto/Port)
(port piece.fs-delete piece.fs-delete.out.path)
(port-direction piece.fs-delete.out.path "out")
(port-name piece.fs-delete.out.path "path")
(port-type piece.fs-delete.out.path legos.onto/string)
(rdf/type piece.fs-delete.out.effect legos.onto/Port)
(port piece.fs-delete piece.fs-delete.out.effect)
(port-direction piece.fs-delete.out.effect "out")
(port-name piece.fs-delete.out.effect "effect")
(port-type piece.fs-delete.out.effect legos.onto/string)
