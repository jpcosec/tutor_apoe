---
sldb:
  by: agent
  at: '2026-12-16T01:21:53Z'
  authority: generated
  via: save_document_payload
# unclear | suggestion | alert
kind: suggestion
# e.g., other_repo
sender_project: kimun
# e.g., target_repo
target_project: tutor_apoe
# ISO 8601 timestamp
created_at: '2026-12-15T21:31:21'
# open | closed
status: closed
# project identity that acknowledged the note
acknowledged_by: tutor_apoe
# ISO 8601 timestamp, set when acknowledged
acknowledged_at: '2026-12-15T22:21:52'
# why the note was acknowledged; empty when no reason was given
ack_reason: 'Integrado con kimun 167ff861 (PR #18); el paquete apos usa rdf/type (PR
  #17)'
# conversation thread/message the note came from, e.g. #hilo/1234
---

# isa ya es builtin en declaraciones

_Describe the incoming message with enough evidence to triage._

Actualización de la corrección anterior: desde kimun aafab1ec 'isa' SÍ es builtin en los archivos de declaraciones y en la sesión — (isa x Clase) funciona sin declararlo. Si el archivo declara, refiere o auto-resuelve su propio isa, ese sigue ganando. rdf/type sigue siendo la forma estándar. Al hacer vendor-update lo tienen.
