(ns legos.decl.fs-list
  "Declaracion del lego piece.fs-list: lo que promete, sus puertos, su efecto, de que es
  implementacion y como se comprueba. Su SelfDoc y su codigo viajan en esta
  misma carpeta de componente; la definicion de lo que es un lego es `legos.onto`."
  {:how :declared :by "legos"}
  (:require [vocab.rdf :as rdf]
            [legos.onto :refer [promises port port-direction port-name port-type effect
                                 implements completion-test has-self]]))

(rdf/type piece.fs-list legos.onto/Piece)
(promises piece.fs-list "fs.list")
(implements piece.fs-list "component:fs-list")
(has-self piece.fs-list "piece.fs-list.self.md")
(completion-test piece.fs-list "legos.fs-list.core-test/lists-respecting-gitignore-and-globs")
(effect piece.fs-list "none")

(rdf/type piece.fs-list.in.path legos.onto/Port)
(port piece.fs-list piece.fs-list.in.path)
(port-direction piece.fs-list.in.path "in")
(port-name piece.fs-list.in.path "path")
(port-type piece.fs-list.in.path legos.onto/string)
(rdf/type piece.fs-list.in.pattern legos.onto/Port)
(port piece.fs-list piece.fs-list.in.pattern)
(port-direction piece.fs-list.in.pattern "in")
(port-name piece.fs-list.in.pattern "pattern")
(port-type piece.fs-list.in.pattern legos.onto/string)
(rdf/type piece.fs-list.in.limit legos.onto/Port)
(port piece.fs-list piece.fs-list.in.limit)
(port-direction piece.fs-list.in.limit "in")
(port-name piece.fs-list.in.limit "limit")
(port-type piece.fs-list.in.limit legos.onto/number)
(rdf/type piece.fs-list.out.entries legos.onto/Port)
(port piece.fs-list piece.fs-list.out.entries)
(port-direction piece.fs-list.out.entries "out")
(port-name piece.fs-list.out.entries "entries")
(port-type piece.fs-list.out.entries legos.onto/strings)
(rdf/type piece.fs-list.out.total legos.onto/Port)
(port piece.fs-list piece.fs-list.out.total)
(port-direction piece.fs-list.out.total "out")
(port-name piece.fs-list.out.total "total")
(port-type piece.fs-list.out.total legos.onto/number)
(rdf/type piece.fs-list.out.truncated legos.onto/Port)
(port piece.fs-list piece.fs-list.out.truncated)
(port-direction piece.fs-list.out.truncated "out")
(port-name piece.fs-list.out.truncated "truncated")
(port-type piece.fs-list.out.truncated legos.onto/truncation)
