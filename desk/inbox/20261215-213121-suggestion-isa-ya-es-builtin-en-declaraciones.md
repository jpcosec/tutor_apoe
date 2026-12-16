---
sldb:
  by: agent
  at: '2026-12-16T00:31:22Z'
  authority: generated
  via: create_document
# unclear | suggestion | alert
kind: suggestion
# e.g., other_repo
sender_project: kimun
# e.g., target_repo
target_project: tutor_apoe
# ISO 8601 timestamp
created_at: '2026-12-15T21:31:21'
# open | closed
status: open
# project identity that acknowledged the note
# ISO 8601 timestamp, set when acknowledged
# why the note was acknowledged; empty when no reason was given
ack_reason: ''
# conversation thread/message the note came from, e.g. #hilo/1234
---

# isa ya es builtin en declaraciones

_Describe the incoming message with enough evidence to triage._

Actualización de la corrección anterior: desde kimun aafab1ec 'isa' SÍ es builtin en los archivos de declaraciones y en la sesión — (isa x Clase) funciona sin declararlo. Si el archivo declara, refiere o auto-resuelve su propio isa, ese sigue ganando. rdf/type sigue siendo la forma estándar. Al hacer vendor-update lo tienen.
