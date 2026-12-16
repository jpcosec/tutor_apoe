(ns vocab.scxml
  "State Chart XML (SCXML): the terms of its state-machine semantics, not its executable XML"
  {:iri "http://www.w3.org/2005/07/scxml#"
   :how :declared
   :by "kimun"
   :origin "declarado a mano desde W3C SCXML 1.0, Recommendation 2015-09-01 (https://www.w3.org/TR/2015/REC-scxml-20150901/), namespace http://www.w3.org/2005/07/scxml. SCXML no publica un vocabulario RDF: cada término toma el nombre de un elemento o atributo del estándar (docs/v2/17-estandares.md §4 y §6.2)"}
  (:require [vocab.rdf :as rdf]
            [vocab.rdfs :as rdfs]))

;; Mapping (docs/v2/17-estandares.md §4): an element nested in another is the
;; relation named after the CHILD element, from the parent to the child; an
;; attribute is the relation named after the attribute, from the element to its
;; value. The root element <scxml> is the class `scxml`. Out of scope on purpose:
;; <script>, <invoke>, <send> (executable XML) and, for now, <parallel>,
;; <history>, compound states, <onentry>/<onexit> and the other executable
;; content but <assign>.

(relation state
          "SCXML §3.3 <state>: B is a <state> child of A (A the <scxml> machine)."
          {:kind :object})
(relation final
          "SCXML §3.7 <final>: B is a <final> child of A; once a machine is in a final state it takes no further transition."
          {:kind :object})
(relation initial
          "SCXML §3.2 attribute `initial` of <scxml>: B is the state machine A starts in."
          {:kind :object})
(relation transition
          "SCXML §3.5 <transition>: B is a <transition> child of state A (A is its source)."
          {:kind :object})
(relation event
          "SCXML §3.5 attribute `event` of <transition> A: a space-separated list of event descriptors B that enable it (§3.12.1)."
          {:kind :datatype})
(relation cond
          "SCXML §3.5 attribute `cond` of <transition> A: the boolean expression B, in the machine's datamodel, that guards it."
          {:kind :datatype})
(relation target
          "SCXML §3.5 attribute `target` of <transition> A: the state B it leaves the machine in."
          {:kind :object})
(relation assign
          "SCXML §5.4 <assign>: B is an <assign> child of <transition> A, executed when A is taken."
          {:kind :object})
(relation location
          "SCXML §5.4 attribute `location` of <assign> A: the location B it writes."
          {:kind :object})
(relation expr
          "SCXML §5.4 attribute `expr` of <assign> A: the value B written at its location."
          {:kind :property})
(relation datamodel
          "SCXML §3.2 attribute `datamodel` of <scxml> A: the name B of the datamodel its `cond` and `expr` are written in."
          {:kind :datatype})

(rdf/type vocab.scxml/scxml rdfs/Class)
(rdfs/label vocab.scxml/scxml "scxml")
(rdfs/comment vocab.scxml/scxml "SCXML §3.2 <scxml>: the root of a state machine.")
(rdfs/isDefinedBy vocab.scxml/scxml #iri "https://www.w3.org/TR/2015/REC-scxml-20150901/")
