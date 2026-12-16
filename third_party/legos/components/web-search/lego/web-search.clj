(ns legos.decl.web-search
  "Declaracion del lego piece.web-search: lo que promete, sus puertos, su efecto, de que es
  implementacion y como se comprueba. Su SelfDoc y su codigo viajan en esta
  misma carpeta; la definicion de lo que es un lego es `legos.onto`."
  {:how :declared :by "legos"}
  (:require [vocab.rdf :as rdf]
            [legos.onto :refer [promises port port-direction port-name port-type effect
                                 implements completion-test has-self]]))

(rdf/type piece.web-search legos.onto/Piece)
(promises piece.web-search "web.search")
(implements piece.web-search "component:web-search")
(has-self piece.web-search "piece.web-search.self.md")
(completion-test piece.web-search "legos.web-search.core-test/parses-exa-mcp-response")
(effect piece.web-search "none")

(rdf/type piece.web-search.in.query legos.onto/Port)
(port piece.web-search piece.web-search.in.query)
(port-direction piece.web-search.in.query "in")
(port-name piece.web-search.in.query "query")
(port-type piece.web-search.in.query legos.onto/string)

(rdf/type piece.web-search.in.num-results legos.onto/Port)
(port piece.web-search piece.web-search.in.num-results)
(port-direction piece.web-search.in.num-results "in")
(port-name piece.web-search.in.num-results "num-results")
(port-type piece.web-search.in.num-results legos.onto/number)

(rdf/type piece.web-search.in.max-chars legos.onto/Port)
(port piece.web-search piece.web-search.in.max-chars)
(port-direction piece.web-search.in.max-chars "in")
(port-name piece.web-search.in.max-chars "max-chars")
(port-type piece.web-search.in.max-chars legos.onto/number)

(rdf/type piece.web-search.out.results legos.onto/Port)
(port piece.web-search piece.web-search.out.results)
(port-direction piece.web-search.out.results "out")
(port-name piece.web-search.out.results "results")
(port-type piece.web-search.out.results legos.onto/array)
