(ns legos.docs
  "Ring 3 projections binding the live Legos Markdown knowledge documents
   (`legos/knowledge/documents/*.md`, formerly tracked by SLDB in `.sldb`)
   to their `legos.onto` classes and SHACL shapes. The files stay the
   sources of truth; these projections are how Kimun reads fields from
   them (`fields get|set`, `extract|render|validate`)."
  {:iri "urn:kimun:pkg:legos:docs:" :how :declared :by "legos"}
  (:require [vocab.dcterms :as dcterms]
            [legos.onto :as onto]))

(def-projection AgentDoc
  "Projection between agent Markdown docs and `legos.onto/AgentShape`."
  {:class legos.onto/Agent
   :shape legos.onto/AgentShape
   :template "---\nid: ⸢rev•id⸥\npromises: ⸢optrev,list•promises⸥\nread: ⸢optrev,list•read⸥\nwrite: ⸢optrev,list•write⸥\n---\n\n# Agent\n"
   :fields {dcterms/identifier {:key "id" :placement :frontmatter}
            legos.onto/promises {:key "promises" :placement :frontmatter}
            legos.onto/can-read {:key "read" :placement :frontmatter}
            legos.onto/can-write {:key "write" :placement :frontmatter}}})

(def-projection SelfDoc
  "Projection between Self Markdown docs and `legos.onto/SelfShape`."
  {:class legos.onto/SelfDocument
   :shape legos.onto/SelfShape
   :template "---\nid: ⸢rev•id⸥\npurpose: ⸢optrev•purpose⸥\nresponsibilities: ⸢optrev,list•responsibilities⸥\ndoes_not: ⸢optrev,list•does_not⸥\n---\n\n# ⸢rev•title⸥\n"
   :fields {dcterms/identifier {:key "id" :placement :frontmatter}
            legos.onto/purpose {:key "purpose" :placement :frontmatter}
            legos.onto/responsibility {:key "responsibilities" :placement :frontmatter}
            legos.onto/does-not {:key "does_not" :placement :frontmatter}
            dcterms/title {:key "title" :placement :title}}})

(def-projection MachineDoc
  "Projection between machine Markdown docs and `legos.onto/MachineShape`."
  {:class legos.onto/Machine
   :shape legos.onto/MachineShape
   :template "---\nid: ⸢rev•id⸥\n---\n\n# ⸢rev•title⸥\n"
   :fields {dcterms/identifier {:key "id" :placement :frontmatter}
            dcterms/title {:key "title" :placement :title}}})

(onto/isa (files "legos/knowledge/documents/agent.zero*.md") legos.onto/Agent)
(onto/isa (files "legos/knowledge/documents/*.self.md") legos.onto/SelfDocument)
(onto/isa (files "components/*/lego/*.self.md") legos.onto/SelfDocument)
(onto/isa (files "legos/compositions/*/*.self.md") legos.onto/SelfDocument)
(onto/isa (files "legos/knowledge/documents/agent.zero.machine.md") legos.onto/Machine)
