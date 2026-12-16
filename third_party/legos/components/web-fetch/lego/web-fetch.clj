(ns legos.decl.web-fetch
  "Declaracion del lego piece.web-fetch: lo que promete, sus puertos, su efecto, de que es
  implementacion y como se comprueba. Su SelfDoc y su codigo viajan en esta
  misma carpeta; la definicion de lo que es un lego es `legos.onto`."
  {:how :declared :by "legos"}
  (:require [vocab.rdf :as rdf]
            [legos.onto :refer [promises port port-direction port-name port-type effect
                                 implements completion-test has-self]]))

(rdf/type piece.web-fetch legos.onto/Piece)
(promises piece.web-fetch "web.fetch")
(implements piece.web-fetch "component:web-fetch")
(has-self piece.web-fetch "piece.web-fetch.self.md")
(completion-test piece.web-fetch "legos.web-fetch.core-test/fetches-converts-and-guards")
(effect piece.web-fetch "none")

(rdf/type piece.web-fetch.in.url legos.onto/Port)
(port piece.web-fetch piece.web-fetch.in.url)
(port-direction piece.web-fetch.in.url "in")
(port-name piece.web-fetch.in.url "url")
(port-type piece.web-fetch.in.url legos.onto/string)

(rdf/type piece.web-fetch.in.format legos.onto/Port)
(port piece.web-fetch piece.web-fetch.in.format)
(port-direction piece.web-fetch.in.format "in")
(port-name piece.web-fetch.in.format "format")
(port-type piece.web-fetch.in.format legos.onto/string)

(rdf/type piece.web-fetch.in.timeout legos.onto/Port)
(port piece.web-fetch piece.web-fetch.in.timeout)
(port-direction piece.web-fetch.in.timeout "in")
(port-name piece.web-fetch.in.timeout "timeout")
(port-type piece.web-fetch.in.timeout legos.onto/number)

(rdf/type piece.web-fetch.out.url legos.onto/Port)
(port piece.web-fetch piece.web-fetch.out.url)
(port-direction piece.web-fetch.out.url "out")
(port-name piece.web-fetch.out.url "url")
(port-type piece.web-fetch.out.url legos.onto/string)

(rdf/type piece.web-fetch.out.status legos.onto/Port)
(port piece.web-fetch piece.web-fetch.out.status)
(port-direction piece.web-fetch.out.status "out")
(port-name piece.web-fetch.out.status "status")
(port-type piece.web-fetch.out.status legos.onto/number)

(rdf/type piece.web-fetch.out.content-type legos.onto/Port)
(port piece.web-fetch piece.web-fetch.out.content-type)
(port-direction piece.web-fetch.out.content-type "out")
(port-name piece.web-fetch.out.content-type "content-type")
(port-type piece.web-fetch.out.content-type legos.onto/string)

(rdf/type piece.web-fetch.out.content legos.onto/Port)
(port piece.web-fetch piece.web-fetch.out.content)
(port-direction piece.web-fetch.out.content "out")
(port-name piece.web-fetch.out.content "content")
(port-type piece.web-fetch.out.content legos.onto/string)

(rdf/type piece.web-fetch.out.truncated legos.onto/Port)
(port piece.web-fetch piece.web-fetch.out.truncated)
(port-direction piece.web-fetch.out.truncated "out")
(port-name piece.web-fetch.out.truncated "truncated")
(port-type piece.web-fetch.out.truncated legos.onto/truncation)
