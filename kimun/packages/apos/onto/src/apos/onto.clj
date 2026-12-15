(ns apos.onto
  "Ring 1 ontology package for the APOS knowledge base over standard
   vocabularies (`dcterms`, `rdfs`, `skos`, `sh`, `prov`): the classes of
   `kbs/kb_models/` (KnowledgeAtom, SourceAtom, BranchNode, Provenance,
   TagNamespace, TutorAgent), the relations between atoms (child-of in the
   taxonomy, tags, provenance entries), the APOS levels (Action/Process/
   Object/Schema) as a SKOS scheme, and the SHACL shapes that replace the
   pydantic models. Spike paso 1: coexists with the Python+sldb build."
  {:iri "urn:kimun:pkg:apos:onto:" :vocab vocab.dcterms :how :declared :by "apos"}
  (:require [vocab.rdf :as rdf]
            [vocab.rdfs :as rdfs]
            [vocab.skos :as skos]
            [vocab.sh :as sh]
            [vocab.dcterms :as dcterms]
            [vocab.prov :as prov]))

(relation isa "Binds files matching A to APOS domain class B." {:kind :object})

;; --- Atom fields (mirrors of kb_models.apos) ---
(relation five-wh-one-plus "Atom A answers the 5WH1+ question B (literal: what|why|how|how_not|when|where|for_whom)." {:kind :datatype})
(relation tag "Atom or branch A carries editorial tag B (literal `namespace:value`)." {:kind :datatype})
(relation child-of "Atom or branch A hangs from branch B in the taxonomy (projection of parent_id; the child_of RelationDoc of the sldb build)." {:kind :object})
(relation answer "Knowledge atom A, section `## Respuesta` text (literal)." {:kind :datatype})
(relation description "Branch node A, section `## Descripción` text (literal)." {:kind :datatype})
(relation provenance-text "Atom A, raw section `## Procedencia` prose as written in desk/atoms (literal)." {:kind :datatype})
(relation has-provenance "Atom A has provenance entry B (a term typed apos.onto/ProvenanceEntry, `<atom-id>#prov-<n>`)." {:kind :object})
(relation has-level "Atom A is about APOS level B (SKOS concept in apos.onto/AposLevel: action, process, object, schema)." {:kind :object})

;; --- Provenance fields (mirrors of kb_models.provenance.Provenance) ---
(relation prov-kind "Provenance entry A is of kind B (literal: book|expert|derived)." {:kind :datatype})
(relation prov-source "Provenance entry A points at SourceDoc B (literal id; the book source)." {:kind :datatype})
(relation prov-chapter "Provenance entry A points at chapter B of its source (literal digits)." {:kind :datatype})
(relation prov-section "Provenance entry A points at section or named part B (literal, e.g. `3.2.1` or `Prefacio`)." {:kind :datatype})
(relation prov-note "Provenance entry A carries note B (literal prose nuance)." {:kind :datatype})
;; Anchoring fields (tutor.anchor / ingest): declared here so the shape is
;; complete, but not emitted by the desk reader in this spike (JP's kimun
;; ingest step owns them; see informe spike-1).
(relation prov-pages "Provenance entry A is anchored at pages B (literal digits; first/last)." {:kind :datatype})
(relation prov-chunk "Provenance entry A is backed by SourceChunk B (literal id)." {:kind :datatype})
(relation prov-excerpt "Provenance entry A quotes excerpt B (literal text of the best chunk)." {:kind :datatype})
(relation prov-anchored "Provenance entry A anchored flag B (literal: true|false)." {:kind :datatype})

;; --- Tag namespaces (mirrors of kb_models.kb_docs.TagNamespaceDoc) ---
(relation namespace-tag "Tag namespace A declares editorial namespace B (literal)." {:kind :datatype})
(relation namespace-parent "Tag namespace A falls under namespace B (literal; empty at the roots)." {:kind :datatype})
(relation namespace-kind "Tag namespace A is of kind B (literal: family|transversal)." {:kind :datatype})
(relation namespace-example "Tag namespace A gives example B (literal tag)." {:kind :datatype})
(relation namespace-meaning "Tag namespace A groups B (literal)." {:kind :datatype})
(relation namespace-use-when "Use namespace A when B (literal)." {:kind :datatype})
(relation namespace-do-not-use-when "Do not use namespace A when B (literal)." {:kind :datatype})

;; --- Tutor agent (mirrors of kb_models.governance.AgentDoc, partial) ---
(relation agent-role "Tutor agent A has runtime role B (literal)." {:kind :datatype})
(relation agent-summary "Tutor agent A in one line: B (literal)." {:kind :datatype})
(relation agent-framing "Tutor agent A, `## Framing` section text (literal)." {:kind :datatype})
(relation agent-instructions "Tutor agent A, `## Instructions` section text (literal)." {:kind :datatype})
(relation agent-projection "Tutor agent A sees projection B (literal name)." {:kind :datatype})

;; --- Classes (mirrors of kbs/kb_models/*.py) ---
(rdf/type apos.onto/KnowledgeAtom rdfs/Class)
(rdf/type apos.onto/SourceAtom rdfs/Class)
(rdfs/subClassOf apos.onto/SourceAtom apos.onto/KnowledgeAtom)
(rdf/type apos.onto/BranchNode rdfs/Class)
(rdf/type apos.onto/ProvenanceEntry rdfs/Class)
(rdf/type apos.onto/TagNamespace rdfs/Class)
(rdf/type apos.onto/TutorAgent rdfs/Class)
(rdf/type apos.onto/TutorProjection rdfs/Class)
(rdf/type apos.onto/SourceDoc rdfs/Class)
(rdf/type apos.onto/ProposedAtom rdfs/Class)

;; --- APOS levels as SKOS concepts (Action/Process/Object/Schema) ---
(rdf/type apos.onto/AposLevel skos/ConceptScheme)
(rdf/type apos.onto/level-action skos/Concept)
(skos/inScheme apos.onto/level-action apos.onto/AposLevel)
(skos/prefLabel apos.onto/level-action "Acción")
(skos/altLabel apos.onto/level-action "Action")

(rdf/type apos.onto/level-process skos/Concept)
(skos/inScheme apos.onto/level-process apos.onto/AposLevel)
(skos/prefLabel apos.onto/level-process "Proceso")
(skos/altLabel apos.onto/level-process "Process")

(rdf/type apos.onto/level-object skos/Concept)
(skos/inScheme apos.onto/level-object apos.onto/AposLevel)
(skos/prefLabel apos.onto/level-object "Objeto")
(skos/altLabel apos.onto/level-object "Object")

(rdf/type apos.onto/level-schema skos/Concept)
(skos/inScheme apos.onto/level-schema apos.onto/AposLevel)
(skos/prefLabel apos.onto/level-schema "Esquema")
(skos/altLabel apos.onto/level-schema "Schema")

;; --- SHACL shapes (equivalents of the pydantic models in kbs/kb_models/) ---
(sh/NodeShape apos.onto/KnowledgeAtomShape
  {sh/targetClass apos.onto/KnowledgeAtom
   sh/property [{sh/path dcterms/identifier sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string}
                {sh/path dcterms/title sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string sh/pattern "\\S"
                 sh/message "A0: a KnowledgeAtom has exactly one non-empty title"}
                {sh/path apos.onto/five-wh-one-plus sh/minCount 1 sh/maxCount 1
                 sh/in ["what" "why" "how" "how_not" "when" "where" "for_whom"]
                 sh/message "A1: a KnowledgeAtom answers exactly one 5WH1+ question"}
                {sh/path apos.onto/tag sh/datatype xsd/string
                 sh/pattern "^[a-z][a-z0-9_]*:[a-z][a-z0-9_.-]*$"
                 sh/message "A2: every tag is `namespace:value` (AtomTag in kb_models.apos)"}
                {sh/path apos.onto/child-of sh/maxCount 1 sh/class apos.onto/BranchNode
                 sh/message "A3: a KnowledgeAtom hangs from at most one BranchNode"}
                {sh/path apos.onto/answer sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string
                 sh/message "A4: a KnowledgeAtom has exactly one answer (## Respuesta)"}
                {sh/path apos.onto/provenance-text sh/maxCount 1 sh/datatype xsd/string}]})

(sh/NodeShape apos.onto/BranchNodeShape
  {sh/targetClass apos.onto/BranchNode
   sh/property [{sh/path dcterms/identifier sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string}
                {sh/path dcterms/title sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string sh/pattern "\\S"}
                {sh/path apos.onto/tag sh/datatype xsd/string
                 sh/pattern "^[a-z][a-z0-9_]*:[a-z][a-z0-9_.-]*$"}
                {sh/path apos.onto/child-of sh/maxCount 1 sh/class apos.onto/BranchNode
                 sh/message "B1: a BranchNode has at most one parent branch (none at the roots)"}
                {sh/path apos.onto/description sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string
                 sh/message "B2: a BranchNode has exactly one description (## Descripción)"}]})

(sh/NodeShape apos.onto/ProvenanceShape
  {sh/targetClass apos.onto/ProvenanceEntry
   sh/property [{sh/path apos.onto/prov-kind sh/minCount 1 sh/maxCount 1
                 sh/in ["book" "expert" "derived"]
                 sh/message "P1: a ProvenanceEntry is book, expert or derived (ProvenanceKind)"}
                {sh/path apos.onto/prov-source sh/maxCount 1 sh/datatype xsd/string}
                {sh/path apos.onto/prov-chapter sh/datatype xsd/string sh/pattern "^[0-9]+$"}
                {sh/path apos.onto/prov-section sh/datatype xsd/string}
                {sh/path apos.onto/prov-note sh/maxCount 1 sh/datatype xsd/string}
                {sh/path apos.onto/prov-pages sh/datatype xsd/string sh/pattern "^[0-9]+$"}
                {sh/path apos.onto/prov-chunk sh/datatype xsd/string}
                {sh/path apos.onto/prov-excerpt sh/maxCount 1 sh/datatype xsd/string}
                {sh/path apos.onto/prov-anchored sh/maxCount 1 sh/in ["true" "false"]}]})

(sh/NodeShape apos.onto/TagNamespaceShape
  {sh/targetClass apos.onto/TagNamespace
   sh/property [{sh/path dcterms/identifier sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string}
                {sh/path dcterms/title sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string}
                {sh/path apos.onto/namespace-tag sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string
                 sh/pattern "^[a-z][a-z0-9_]*$"}
                {sh/path apos.onto/namespace-parent sh/maxCount 1 sh/datatype xsd/string}
                {sh/path apos.onto/namespace-kind sh/minCount 1 sh/maxCount 1
                 sh/in ["family" "transversal"]}
                {sh/path apos.onto/namespace-example sh/datatype xsd/string}
                {sh/path apos.onto/namespace-meaning sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string}
                {sh/path apos.onto/namespace-use-when sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string}
                {sh/path apos.onto/namespace-do-not-use-when sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string}]})

(sh/NodeShape apos.onto/TutorAgentShape
  {sh/targetClass apos.onto/TutorAgent
   sh/property [{sh/path dcterms/identifier sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string}
                {sh/path dcterms/title sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string}
                {sh/path apos.onto/agent-role sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string}
                {sh/path apos.onto/agent-summary sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string}
                {sh/path apos.onto/agent-projection sh/maxCount 1 sh/datatype xsd/string}
                {sh/path apos.onto/agent-framing sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string}
                {sh/path apos.onto/agent-instructions sh/minCount 1 sh/maxCount 1 sh/datatype xsd/string}]})
