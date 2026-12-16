(ns legos.decl.fs-write
  "Declaracion del lego piece.fs-write: lo que promete, sus puertos, su efecto, de que es
  implementacion y como se comprueba. Su SelfDoc y su codigo viajan en esta
  misma carpeta de componente; la definicion de lo que es un lego es `legos.onto`."
  {:how :declared :by "legos"}
  (:require [vocab.rdf :as rdf]
            [legos.onto :refer [promises port port-direction port-name port-type effect
                                 implements completion-test has-self]]))

(rdf/type piece.fs-write legos.onto/Piece)
(promises piece.fs-write "fs.write")
(implements piece.fs-write "component:fs-write")
(has-self piece.fs-write "piece.fs-write.self.md")
(completion-test piece.fs-write "legos.fs-write.core-test/requires-reading-existing-files")
(effect piece.fs-write "file/write")

(rdf/type piece.fs-write.in.path legos.onto/Port)
(port piece.fs-write piece.fs-write.in.path)
(port-direction piece.fs-write.in.path "in")
(port-name piece.fs-write.in.path "path")
(port-type piece.fs-write.in.path legos.onto/string)
(rdf/type piece.fs-write.in.content legos.onto/Port)
(port piece.fs-write piece.fs-write.in.content)
(port-direction piece.fs-write.in.content "in")
(port-name piece.fs-write.in.content "content")
(port-type piece.fs-write.in.content legos.onto/string)
(rdf/type piece.fs-write.out.path legos.onto/Port)
(port piece.fs-write piece.fs-write.out.path)
(port-direction piece.fs-write.out.path "out")
(port-name piece.fs-write.out.path "path")
(port-type piece.fs-write.out.path legos.onto/string)
(rdf/type piece.fs-write.out.bytes legos.onto/Port)
(port piece.fs-write piece.fs-write.out.bytes)
(port-direction piece.fs-write.out.bytes "out")
(port-name piece.fs-write.out.bytes "bytes")
(port-type piece.fs-write.out.bytes legos.onto/number)
(rdf/type piece.fs-write.out.created legos.onto/Port)
(port piece.fs-write piece.fs-write.out.created)
(port-direction piece.fs-write.out.created "out")
(port-name piece.fs-write.out.created "created")
(port-type piece.fs-write.out.created legos.onto/boolean)
(rdf/type piece.fs-write.out.effect legos.onto/Port)
(port piece.fs-write piece.fs-write.out.effect)
(port-direction piece.fs-write.out.effect "out")
(port-name piece.fs-write.out.effect "effect")
(port-type piece.fs-write.out.effect legos.onto/string)
