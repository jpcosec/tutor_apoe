(ns legos.machine
  "La maquina de estados documental del agente como SCXML declarado sobre
   Kimun (`kimun.scxml.interface`): fuente unica del ciclo; el
   documento legos/knowledge/documents/agent.zero.machine.md lo resume.

   Ciclo: received -prepare-> prepared -invoke-> offering -observe->
   running -propose-> validating -accept-> completed; todo estado no
   final puede --reject--> failed o --cancel--> cancelled, y una
   retraccion (on_delete) cierra en cancelled. El estado de un agente vive
   en su proposicion `legos.onto/state` (unica vigente; las transiciones
   la reemplazan, nunca mutan en silencio)."
  {:how :declared :by "legos"}
  (:require [vocab.rdf :as rdf]
            [vocab.sh :as sh]
            [vocab.scxml :as scxml]
            [legos.onto :as onto]))

;; <scxml initial="received" datamodel="datalog">, ligado a todo legos.onto/Agent
(rdf/type legos.machine/AgentMachine scxml/scxml)
(sh/targetClass legos.machine/AgentMachine legos.onto/Agent)
(sh/path legos.machine/AgentMachine legos.onto/state)
(scxml/datamodel legos.machine/AgentMachine "datalog")
(scxml/initial legos.machine/AgentMachine legos.onto/received)
(scxml/state legos.machine/AgentMachine legos.onto/received)
(scxml/state legos.machine/AgentMachine legos.onto/prepared)
(scxml/state legos.machine/AgentMachine legos.onto/offering)
(scxml/state legos.machine/AgentMachine legos.onto/running)
(scxml/state legos.machine/AgentMachine legos.onto/validating)
(scxml/final legos.machine/AgentMachine legos.onto/completed)
(scxml/final legos.machine/AgentMachine legos.onto/failed)
(scxml/final legos.machine/AgentMachine legos.onto/cancelled)

;; received --prepare--> prepared
(scxml/transition legos.onto/received legos.machine/t-prepare)
(scxml/event legos.machine/t-prepare "prepare")
(scxml/target legos.machine/t-prepare legos.onto/prepared)
(scxml/transition legos.onto/received legos.machine/t-received-reject)
(scxml/event legos.machine/t-received-reject "reject")
(scxml/target legos.machine/t-received-reject legos.onto/failed)
(scxml/transition legos.onto/received legos.machine/t-received-cancel)
(scxml/event legos.machine/t-received-cancel "cancel")
(scxml/target legos.machine/t-received-cancel legos.onto/cancelled)

;; prepared --invoke--> offering
(scxml/transition legos.onto/prepared legos.machine/t-invoke)
(scxml/event legos.machine/t-invoke "invoke")
(scxml/target legos.machine/t-invoke legos.onto/offering)
(scxml/transition legos.onto/prepared legos.machine/t-prepared-reject)
(scxml/event legos.machine/t-prepared-reject "reject")
(scxml/target legos.machine/t-prepared-reject legos.onto/failed)
(scxml/transition legos.onto/prepared legos.machine/t-prepared-cancel)
(scxml/event legos.machine/t-prepared-cancel "cancel")
(scxml/target legos.machine/t-prepared-cancel legos.onto/cancelled)

;; offering --observe--> running
(scxml/transition legos.onto/offering legos.machine/t-observe)
(scxml/event legos.machine/t-observe "observe")
(scxml/target legos.machine/t-observe legos.onto/running)
(scxml/transition legos.onto/offering legos.machine/t-offering-reject)
(scxml/event legos.machine/t-offering-reject "reject")
(scxml/target legos.machine/t-offering-reject legos.onto/failed)
(scxml/transition legos.onto/offering legos.machine/t-offering-cancel)
(scxml/event legos.machine/t-offering-cancel "cancel")
(scxml/target legos.machine/t-offering-cancel legos.onto/cancelled)

;; running --propose--> validating
(scxml/transition legos.onto/running legos.machine/t-propose)
(scxml/event legos.machine/t-propose "propose")
(scxml/target legos.machine/t-propose legos.onto/validating)
(scxml/transition legos.onto/running legos.machine/t-running-reject)
(scxml/event legos.machine/t-running-reject "reject")
(scxml/target legos.machine/t-running-reject legos.onto/failed)
(scxml/transition legos.onto/running legos.machine/t-running-cancel)
(scxml/event legos.machine/t-running-cancel "cancel")
(scxml/target legos.machine/t-running-cancel legos.onto/cancelled)

;; validating --accept--> completed (final)
(scxml/transition legos.onto/validating legos.machine/t-accept)
(scxml/event legos.machine/t-accept "accept")
(scxml/target legos.machine/t-accept legos.onto/completed)
(scxml/transition legos.onto/validating legos.machine/t-validating-reject)
(scxml/event legos.machine/t-validating-reject "reject")
(scxml/target legos.machine/t-validating-reject legos.onto/failed)
(scxml/transition legos.onto/validating legos.machine/t-validating-cancel)
(scxml/event legos.machine/t-validating-cancel "cancel")
(scxml/target legos.machine/t-validating-cancel legos.onto/cancelled)

;; on_delete: retraer un agente no-final lo cierra en cancelled
(scxml/transition legos.onto/received legos.machine/t-retract-received)
(scxml/event legos.machine/t-retract-received "retract")
(scxml/target legos.machine/t-retract-received legos.onto/cancelled)
(scxml/transition legos.onto/prepared legos.machine/t-retract-prepared)
(scxml/event legos.machine/t-retract-prepared "retract")
(scxml/target legos.machine/t-retract-prepared legos.onto/cancelled)
(scxml/transition legos.onto/offering legos.machine/t-retract-offering)
(scxml/event legos.machine/t-retract-offering "retract")
(scxml/target legos.machine/t-retract-offering legos.onto/cancelled)
(scxml/transition legos.onto/running legos.machine/t-retract-running)
(scxml/event legos.machine/t-retract-running "retract")
(scxml/target legos.machine/t-retract-running legos.onto/cancelled)
(scxml/transition legos.onto/validating legos.machine/t-retract-validating)
(scxml/event legos.machine/t-retract-validating "retract")
(scxml/target legos.machine/t-retract-validating legos.onto/cancelled)
