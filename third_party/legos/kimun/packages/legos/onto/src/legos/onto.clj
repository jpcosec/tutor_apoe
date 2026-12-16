(ns legos.onto
  "Ring 1 ontology package for Legos over standard vocabularies (`dcterms`,
   `rdfs`, `sh`): the `Piece` contract classes (Piece, Agent, KnowledgeWorld,
   JevPolicy, Machine, SelfDocument), the composition relations (`uses`,
   `promises`, `can-read`, `can-write`, `gates`, `has-self`) and SHACL shapes
   for Piece and Agent. kimun reemplaza a SLDB como capa de documentos/grafo:
   lo que antes eran AgentDoc/SelfDoc/RelationDoc en `.sldb` son ahora
   declaraciones como esta, evaluadas a proposiciones."
  {:iri "urn:kimun:pkg:legos:onto:" :vocab vocab.dcterms :how :declared :by "legos"}
  (:require [vocab.rdf :as rdf]
            [vocab.rdfs :as rdfs]
            [vocab.sh :as sh]
            [vocab.skos :as skos]
            [vocab.dcterms :as dcterms]))

(relation isa "Binds A to Legos domain class B." {:kind :object})
(relation uses "Agent A composes piece B." {:kind :object})
(relation promises "Piece A promises capability B (literal capability id)." {:kind :datatype})
(relation can-read "Agent A may read knowledge scope B (literal scope id)." {:kind :datatype})
(relation can-write "Agent A may write knowledge scope B (literal scope id)." {:kind :datatype})
(relation gates "Jev policy A gates decision action B (literal action id)." {:kind :datatype})
(relation has-self "Piece A declares its Self document at path B (literal path, relative to the lego folder)." {:kind :datatype})
(relation port "Piece A has port B (a term typed legos.onto/Port)." {:kind :object})
(relation port-direction "Port A flows `in` or `out` of its Piece (literal)." {:kind :datatype})
(relation port-name "Name of port A (literal)." {:kind :datatype})
(relation port-type "Type of port A: a term typed legos.onto/DataType (a primitive of this package or a declared record or list type)." {:kind :object})
(relation why-any "Port or field A has type `any` because B (literal text); `any` is only valid with its reason." {:kind :datatype})

;; Declared types (PLAN 24): the shape of the data is in the graph, not in prose.
(relation datatype-name "Name of data type A (literal; unique)." {:kind :datatype})
(relation datatype-field "Record type A has field B (a term typed legos.onto/Field)." {:kind :object})
(relation datatype-items "List type A holds items of type B (a term typed legos.onto/DataType)." {:kind :object})
(relation field-name "Name of field A (literal)." {:kind :datatype})
(relation field-type "Type of field A (a term typed legos.onto/DataType)." {:kind :object})
(relation field-required "Whether field A must be present in a value of its record type (literal `true` or `false`)." {:kind :datatype})
(relation effect "Piece A declares one of its side-effect kinds B (literal: `none` only when it is the sole one, else reversible kinds such as `file/write`, `file/delete`, `knowledge/assert`)." {:kind :datatype})
(relation completion-test "Piece A is checked by the test B (literal `<test-ns>/<deftest>`)." {:kind :datatype})
(relation responsibility "Self document A states responsibility B (literal text)." {:kind :datatype})
(relation does-not "Self document A states a limit B: something its Piece does not do (literal text)." {:kind :datatype})
(relation anchors "A is the text (anchor node) that B stands on." {:kind :object})
(relation state "Current lifecycle state of A (SKOS concept B in legos.onto/AgentState)." {:kind :object})
(relation purpose "Declared purpose of A (literal text)." {:kind :datatype})
(relation jev-question "Jev policy A asks question B (literal text)." {:kind :datatype})
(relation jev-min-confidence "Minimum confidence of Jev policy A (literal number)." {:kind :datatype})
(relation jev-option "Jev policy A offers option B." {:kind :object})
(relation jev-option-target "Jev option A authorizes target B." {:kind :object})
(relation fork-of "Fork A is a sub-turn delegated by agent B." {:kind :object})
(relation fork-goal "Fork A was delegated goal B (literal text)." {:kind :datatype})
(relation fork-result "Fork A compressed result summary B (literal text)." {:kind :datatype})
(relation fork-status "Fork A final status B (literal)." {:kind :datatype})
(relation fork-trace "Fork A full trace lives in record B (literal record id)." {:kind :datatype})
(relation effect-kind "Effect A is of kind B (literal: file/write, file/delete, knowledge/assert...)." {:kind :datatype})
(relation effect-execution "Effect A was produced by execution B (literal execution id)." {:kind :datatype})
(relation effect-path "Effect A touched path or target B (literal)." {:kind :datatype})
(relation effect-edn "Effect A in full, with its before/after snapshots (literal EDN)." {:kind :datatype})
(relation composes "Piece A is the composition B of existing pieces (literal EDN: inputs, outputs, steps, result)." {:kind :datatype})
(relation implements "Piece A is implemented by B (literal `component:<name>` or `composition:<name>`; the component's interface exposes `execute`)." {:kind :datatype})

;; Reflections (PLAN 23): what the agent affirmed about a process before encapsulating it,
;; kept in the context `legos.reflections` whether the reflection held or not.
(relation reflection-of "Reflection A is about the piece or process B (literal id)." {:kind :datatype})
(relation reflection-need "Reflection A was triggered by the need B (literal EDN: kind and task)." {:kind :datatype})
(relation reflection-evidence "Reflection A cites the record B as evidence (literal record id)." {:kind :datatype})
(relation reflection-prediction "Reflection A declared the prediction B (literal EDN) before running it." {:kind :datatype})
(relation reflection-status "Reflection A ended as B (literal: declared, accepted, contradicted, port-mismatch, prediction-failed, malformed, shape-invalid)." {:kind :datatype})
(relation reflection-edn "Reflection A in full: its abstraction and what contradicted it (literal EDN)." {:kind :datatype})

;; Classes of the common Piece contract (spec section 3)
(rdf/type legos.onto/Piece rdfs/Class)
(rdf/type legos.onto/Port rdfs/Class)
(rdf/type legos.onto/DataType rdfs/Class)
(rdf/type legos.onto/Field rdfs/Class)
(rdf/type legos.onto/Agent rdfs/Class)
;; An Agent is not a Piece-lego: it is the unit that assembles the set (it `uses` Pieces),
;; so the lego rules L1-L6 (and L7-L9 for their ports) do not apply to it (AgentShape has its own).
(rdf/type legos.onto/KnowledgeWorld rdfs/Class)
(rdfs/subClassOf legos.onto/KnowledgeWorld legos.onto/Piece)
(rdf/type legos.onto/JevPolicy rdfs/Class)
(rdf/type legos.onto/Machine rdfs/Class)
(rdf/type legos.onto/SelfDocument rdfs/Class)

;; Primitive data types: the only types without declared structure. `object` is not one of
;; them: a record is a DataType with fields. `any` and `array` are explicit: `any` needs its
;; reason (`why-any`, rule L29) and `array` is a list whose items are not declared.
(rdf/type legos.onto/string legos.onto/DataType)
(datatype-name legos.onto/string "string")
(rdf/type legos.onto/number legos.onto/DataType)
(datatype-name legos.onto/number "number")
(rdf/type legos.onto/boolean legos.onto/DataType)
(datatype-name legos.onto/boolean "boolean")
(rdf/type legos.onto/array legos.onto/DataType)
(datatype-name legos.onto/array "array")
(rdf/type legos.onto/any legos.onto/DataType)
(datatype-name legos.onto/any "any")

;; Shared structured types (used by more than one lego; the others live in the package of
;; the lego that produces them).
(rdf/type legos.onto/strings legos.onto/DataType)
(datatype-name legos.onto/strings "strings")
(datatype-items legos.onto/strings legos.onto/string)

(rdf/type legos.onto/line-range legos.onto/DataType)
(datatype-name legos.onto/line-range "line-range")
(datatype-items legos.onto/line-range legos.onto/number)

(rdf/type legos.onto/truncation legos.onto/DataType)
(datatype-name legos.onto/truncation "truncation")
(rdf/type legos.onto/truncation.shown legos.onto/Field)
(datatype-field legos.onto/truncation legos.onto/truncation.shown)
(field-name legos.onto/truncation.shown "shown")
(field-type legos.onto/truncation.shown legos.onto/line-range)
(field-required legos.onto/truncation.shown "true")
(rdf/type legos.onto/truncation.total legos.onto/Field)
(datatype-field legos.onto/truncation legos.onto/truncation.total)
(field-name legos.onto/truncation.total "total")
(field-type legos.onto/truncation.total legos.onto/number)
(field-required legos.onto/truncation.total "true")
(rdf/type legos.onto/truncation.total-bytes legos.onto/Field)
(datatype-field legos.onto/truncation legos.onto/truncation.total-bytes)
(field-name legos.onto/truncation.total-bytes "total-bytes")
(field-type legos.onto/truncation.total-bytes legos.onto/number)
(field-required legos.onto/truncation.total-bytes "false")
(rdf/type legos.onto/truncation.next legos.onto/Field)
(datatype-field legos.onto/truncation legos.onto/truncation.next)
(field-name legos.onto/truncation.next "next")
(field-type legos.onto/truncation.next legos.onto/string)
(field-required legos.onto/truncation.next "false")
(rdf/type legos.onto/truncation.full-path legos.onto/Field)
(datatype-field legos.onto/truncation legos.onto/truncation.full-path)
(field-name legos.onto/truncation.full-path "full-path")
(field-type legos.onto/truncation.full-path legos.onto/string)
(field-required legos.onto/truncation.full-path "false")
(rdf/type legos.onto/truncation.lines-cut legos.onto/Field)
(datatype-field legos.onto/truncation legos.onto/truncation.lines-cut)
(field-name legos.onto/truncation.lines-cut "lines-cut")
(field-type legos.onto/truncation.lines-cut legos.onto/boolean)
(field-required legos.onto/truncation.lines-cut "false")
(rdf/type legos.onto/truncation.body-limit-bytes legos.onto/Field)
(datatype-field legos.onto/truncation legos.onto/truncation.body-limit-bytes)
(field-name legos.onto/truncation.body-limit-bytes "body-limit-bytes")
(field-type legos.onto/truncation.body-limit-bytes legos.onto/number)
(field-required legos.onto/truncation.body-limit-bytes "false")

;; Types shared by several legos (knowledge read and write, quotes of explain-compose)
(rdf/type legos.onto/proposition legos.onto/DataType)
(datatype-name legos.onto/proposition "proposition")
(rdf/type legos.onto/proposition.r legos.onto/Field)
(datatype-field legos.onto/proposition legos.onto/proposition.r)
(field-name legos.onto/proposition.r "r")
(field-type legos.onto/proposition.r legos.onto/string)
(field-required legos.onto/proposition.r "true")
(rdf/type legos.onto/proposition.a legos.onto/Field)
(datatype-field legos.onto/proposition legos.onto/proposition.a)
(field-name legos.onto/proposition.a "a")
(field-type legos.onto/proposition.a legos.onto/any)
(field-required legos.onto/proposition.a "true")
(why-any legos.onto/proposition.a "the subject is a term, given as a map or as its id")
(rdf/type legos.onto/proposition.b legos.onto/Field)
(datatype-field legos.onto/proposition legos.onto/proposition.b)
(field-name legos.onto/proposition.b "b")
(field-type legos.onto/proposition.b legos.onto/any)
(field-required legos.onto/proposition.b "false")
(why-any legos.onto/proposition.b "the object is a term or a literal, whatever the relation asks for")
(rdf/type legos.onto/proposition.context legos.onto/Field)
(datatype-field legos.onto/proposition legos.onto/proposition.context)
(field-name legos.onto/proposition.context "context")
(field-type legos.onto/proposition.context legos.onto/string)
(field-required legos.onto/proposition.context "false")

(rdf/type legos.onto/propositions legos.onto/DataType)
(datatype-name legos.onto/propositions "propositions")
(datatype-items legos.onto/propositions legos.onto/proposition)

(rdf/type legos.onto/quote legos.onto/DataType)
(datatype-name legos.onto/quote "quote")
(rdf/type legos.onto/quote.reference legos.onto/Field)
(datatype-field legos.onto/quote legos.onto/quote.reference)
(field-name legos.onto/quote.reference "reference")
(field-type legos.onto/quote.reference legos.onto/string)
(field-required legos.onto/quote.reference "true")
(rdf/type legos.onto/quote.text legos.onto/Field)
(datatype-field legos.onto/quote legos.onto/quote.text)
(field-name legos.onto/quote.text "text")
(field-type legos.onto/quote.text legos.onto/string)
(field-required legos.onto/quote.text "true")

(rdf/type legos.onto/quotes legos.onto/DataType)
(datatype-name legos.onto/quotes "quotes")
(datatype-items legos.onto/quotes legos.onto/quote)

;; SKOS AgentState scheme & concepts (the agent.zero.machine lifecycle)
(rdf/type legos.onto/AgentState skos/ConceptScheme)
(rdf/type legos.onto/received skos/Concept)
(skos/inScheme legos.onto/received legos.onto/AgentState)
(skos/prefLabel legos.onto/received "received")
(rdf/type legos.onto/prepared skos/Concept)
(skos/inScheme legos.onto/prepared legos.onto/AgentState)
(skos/prefLabel legos.onto/prepared "prepared")
(rdf/type legos.onto/offering skos/Concept)
(skos/inScheme legos.onto/offering legos.onto/AgentState)
(skos/prefLabel legos.onto/offering "offering")
(rdf/type legos.onto/running skos/Concept)
(skos/inScheme legos.onto/running legos.onto/AgentState)
(skos/prefLabel legos.onto/running "running")
(rdf/type legos.onto/validating skos/Concept)
(skos/inScheme legos.onto/validating legos.onto/AgentState)
(skos/prefLabel legos.onto/validating "validating")
(rdf/type legos.onto/completed skos/Concept)
(skos/inScheme legos.onto/completed legos.onto/AgentState)
(skos/prefLabel legos.onto/completed "completed")
(rdf/type legos.onto/failed skos/Concept)
(skos/inScheme legos.onto/failed legos.onto/AgentState)
(skos/prefLabel legos.onto/failed "failed")
(rdf/type legos.onto/cancelled skos/Concept)
(skos/inScheme legos.onto/cancelled legos.onto/AgentState)
(skos/prefLabel legos.onto/cancelled "cancelled")

;; SHACL shapes. Every restriction carries a citable rule id (L1..Ln) in its
;; `sh:message`; legos' `lego_contract_test` has one deftest per rule.
;; A Piece (a lego): identity, capability, typed ports, effect, implementation,
;; completion tests and Self document.
(sh/NodeShape legos.onto/PieceShape
  {sh/targetClass legos.onto/Piece
   sh/property [{sh/path legos.onto/promises sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string
                 sh/message "L1: a Piece promises exactly one capability"}
                {sh/path legos.onto/port sh/minCount 1 sh/class legos.onto/Port
                 sh/message "L2: a Piece declares at least one port, and every port is a legos.onto/Port"}
                {sh/path legos.onto/effect sh/minCount 1 sh/datatype xsd/string
                 sh/pattern "^(none|[a-z]+/[a-z-]+)$"
                 sh/message "L3: a Piece declares at least one effect kind: `none` or kinds such as `file/write`"}
                {sh/path legos.onto/implements sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string
                 sh/pattern "^(component|composition):[a-z][a-z0-9-]*$"
                 sh/message "L4: a Piece declares exactly one implementation: `component:<name>` or `composition:<name>`"}
                {sh/path legos.onto/completion-test sh/minCount 1 sh/datatype xsd/string
                 sh/pattern "^([a-z][a-z0-9.-]*/[a-z][a-z0-9-]*|cases:[a-z][a-z0-9-]*)$"
                 sh/message "L5: a Piece names at least one completion test as `<test-ns>/<deftest>`, or `cases:<id>` for a composed lego"}
                {sh/path legos.onto/has-self sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string
                 sh/pattern "\\.self\\.md$"
                 sh/message "L6: a Piece declares exactly one Self document (`*.self.md`)"}]})

;; A Port is a node of its own so type compatibility between ports is queryable.
(sh/NodeShape legos.onto/PortShape
  {sh/targetClass legos.onto/Port
   sh/property [{sh/path legos.onto/port-direction sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string
                 sh/pattern "^(in|out)$"
                 sh/message "L7: a Port has exactly one direction, `in` or `out`"}
                {sh/path legos.onto/port-name sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string
                 sh/pattern "^[a-z][a-z0-9_-]*$"
                 sh/message "L8: a Port has exactly one name"}
                {sh/path legos.onto/port-type sh/minCount 1 sh/maxCount 1 sh/class legos.onto/DataType
                 sh/message "L9: a Port has exactly one type, a declared DataType (a primitive or a declared structure; `object` without structure is not a type)"}
                {sh/path legos.onto/why-any sh/maxCount 1 sh/datatype xsd/string
                 sh/message "L9: a Port states at most one reason for its type `any`"}]})

;; Declared types (PLAN 24). A DataType is a primitive (above), a list (`datatype-items`) or a
;; record (`datatype-field`s); a Field is a node of its own, like a Port.
(sh/NodeShape legos.onto/DataTypeShape
  {sh/targetClass legos.onto/DataType
   sh/property [{sh/path legos.onto/datatype-name sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string
                 sh/pattern "^[a-z][a-z0-9-]*$"
                 sh/message "L21: a DataType has exactly one name (lowercase words joined by hyphens)"}
                {sh/path legos.onto/datatype-items sh/maxCount 1 sh/class legos.onto/DataType
                 sh/message "L22: a list DataType has exactly one items type, a declared DataType"}
                {sh/path legos.onto/datatype-field sh/class legos.onto/Field
                 sh/message "L23: every field of a record DataType is a legos.onto/Field"}]})

(sh/NodeShape legos.onto/FieldShape
  {sh/targetClass legos.onto/Field
   sh/property [{sh/path legos.onto/field-name sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string
                 sh/pattern "^[a-z][a-z0-9_-]*$"
                 sh/message "L24: a Field has exactly one name"}
                {sh/path legos.onto/field-type sh/minCount 1 sh/maxCount 1 sh/class legos.onto/DataType
                 sh/message "L25: a Field has exactly one type, a declared DataType"}
                {sh/path legos.onto/field-required sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string
                 sh/pattern "^(true|false)$"
                 sh/message "L26: a Field states whether it is required (`true` or `false`)"}
                {sh/path legos.onto/why-any sh/maxCount 1 sh/datatype xsd/string
                 sh/message "L26: a Field states at most one reason for its type `any`"}]})

(sh/NodeShape legos.onto/AgentShape
  {sh/targetClass legos.onto/Agent
   sh/property [{sh/path dcterms/identifier sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string}
                {sh/path legos.onto/promises sh/datatype xsd/string}
                {sh/path legos.onto/can-read sh/datatype xsd/string}
                {sh/path legos.onto/can-write sh/datatype xsd/string}
                {sh/path legos.onto/uses sh/class legos.onto/Piece
                 sh/message "L13: an Agent only uses declared Pieces"}]})

(sh/NodeShape legos.onto/SelfShape
  {sh/targetClass legos.onto/SelfDocument
   sh/property [{sh/path dcterms/identifier sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string}
                {sh/path legos.onto/purpose sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string
                 sh/message "L10: a Self document states exactly one purpose"}
                {sh/path legos.onto/responsibility sh/minCount 1 sh/datatype xsd/string
                 sh/message "L11: a Self document states at least one responsibility"}
                {sh/path legos.onto/does-not sh/minCount 1 sh/datatype xsd/string
                 sh/message "L12: a Self document states at least one thing its Piece does not do"}
                {sh/path dcterms/title sh/maxCount 1 sh/datatype xsd/string}]})

(sh/NodeShape legos.onto/MachineShape
  {sh/targetClass legos.onto/Machine
   sh/property [{sh/path dcterms/identifier sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string}
                {sh/path dcterms/title sh/maxCount 1 sh/datatype xsd/string}]})
