(ns kimun.rdf.engine
  "The port to the semantic engines (docs/v2/drafts/decisiones-pendientes.md,
   «Respuestas con los principios del dueño»: rdflib, owlrl, pySHACL and
   Oxigraph are used through an adapter, never reimplemented). kimun talks to
   them only through `SemanticEngine`; `kimun.lib.rdf.process` implements it
   with the long-lived Python process of `adapters/semantic/`.

   Formats are keywords: `:turtle`, `:trig`, `:nquads`, `:nt`, `:xml`. Every
   method raises `:semantic/*` (`kimun.kernel.base.err/raise`):
   `:semantic/unavailable`, `:semantic/timeout`, `:semantic/process-died`, and
   the errors of the engine `:semantic/parse-error`, `:semantic/bad-request`,
   `:semantic/unknown-op` (with `:message` and `:line`).")

(defprotocol SemanticEngine
  "What kimun asks of a semantic engine."
  (health [engine]
    "`{:python :rdflib :owlrl :pyshacl :pyoxigraph :pid}`: the versions the engine runs and its process id.")
  (parse [engine text fmt]
    "Reads `text` in format `fmt`: `{:triples n :graphs [named graph IRIs, sorted]}`.")
  (serialize [engine text from to]
    "Reads `text` in format `from` and writes it in format `to`: `{:text s}`.")
  (isomorphic [engine a b]
    "Compares `a` and `b`, each `{:text s :format fmt}`, graph by graph:
     `{:isomorphic bool :only-a [N-Quads lines] :only-b [...]}` (at most 50 a side).")
  (triples [engine text fmt]
    "Reads `text` in format `fmt` and returns `{:triples [{:s T :p T :o T} ...]}`
     in N-Triples order, where T is `{:iri s}`, `{:bnode id}` or `{:literal lex :datatype iri-or-nil :lang s-or-nil}`.")
  (sparql [engine data query]
    "Executes read-only SPARQL `query` over `data` `{:text s :format fmt}` and
     returns `{:engine :form :vars :rows :boolean :triples}`.")
  (reason [engine data profile]
    "Runs owlrl (`profile` `:owlrl` or `:rdfs`, no axiomatic triples) over
     `data` `{:text s :format fmt}`: `{:engine \"owlrl <v>\" :inferred \"<sorted N-Triples>\"}`.")
  (validate [engine data shapes]
    "Validates `data` against `shapes` (each `{:text s :format fmt}`) with pySHACL:
     `{:engine :conforms :results [{:focus :path :value :severity :source_shape
     :constraint_component :message}]}`, terms in N3.")
  (close [engine]
    "Stops the engine; the next call starts it again."))
