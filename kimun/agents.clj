(ns tutor.agents
  "Declaracion del agente del tutor sobre `legos.onto` (legos como libreria,
   no vendorizado): `agent.tutor-apos` compone piezas de legos
   (`decide`, `knowledge.read`, `goal.verify`, `explain.compose`) y la pieza
   propia del tutor `piece.apos-explore`, que explora la base APOS con la
   busqueda de Kimun filtrada a `apos.onto/KnowledgeAtom`. Solo lectura: sin
   `knowledge.write`, sin `can-write` y sin piezas `fs-*` —el turno solo
   puede explorar, leer y citar. La persona/politica de citas del pack APOS
   la inyecta el host en la meta del turno (goal), como en el diseno del
   spike paso 2; el marco documental del agente es el generado en
   `kbs/apos-kimun/agent/agent-tutor-apos.md`."
  {:how :declared :by "tutor-apoe"}
  (:require [vocab.rdf :as rdf]
            [vocab.dcterms :as dcterms]
            [legos.onto :refer [uses can-read state anchors]]))

(rdf/type agent.tutor-apos legos.onto/Agent)
(dcterms/identifier agent.tutor-apos "agent.tutor-apos")

;; --- agent.tutor-apos: solo lectura, espejo de deny_if_no_context ---
(uses agent.tutor-apos piece.decide)
(uses agent.tutor-apos piece.knowledge-read)
(uses agent.tutor-apos piece.goal-verify)
(uses agent.tutor-apos piece.explain-compose)
(uses agent.tutor-apos piece.apos-explore)
(can-read agent.tutor-apos "own")
;; sin can-write y sin knowledge.write/fs-*: la escritura queda denegada
;; por declaracion y ademas no hay pieza escritora en la composicion.

;; estado inicial de la maquina documental (legos.machine/AgentMachine)
(state agent.tutor-apos legos.onto/received)

;; ancla: el termino del agente se apoya en su documento generado
(anchors agent.tutor-apos (at "kbs/apos-kimun/agent/agent-tutor-apos.md" ["agent.tutor-apos"]))
