---
sldb:
  by: agent
  at: '2026-12-18T00:26:44Z'
  authority: generated
  via: create_document
# unclear | suggestion | alert
kind: alert
# e.g., other_repo
sender_project: tutor_apoe
# e.g., target_repo
target_project: tutor_apoe
# ISO 8601 timestamp
created_at: '2026-12-17T21:26:29'
# open: the note is deleted on ack, never closed
status: open
# project identity that acknowledged the note
# ISO 8601 timestamp, set when acknowledged
# why the note was acknowledged; empty when no reason was given
ack_reason: ''
# conversation thread/message the note came from, e.g. #hilo/1234
---

# deskops cambió de paquete: el store tiene 1 referencias a deskops.core.models que hay que migrar

_Describe the incoming message with enough evidence to triage._

deskops integró su corte (commit 6f23b622f en deskops main, 17-12): el paquete viejo se borró y el nuevo vive en deskops.models. Este repo tiene 1 model_ref con deskops.core.models en .sldb/store.yaml, y esos modelos ya no cargan. Migración (de /home/jp/proyectos/SLDB_1/deskops/MIGRATE.md):
sed -i 's|deskops\.core\.models:|deskops.models:|g; s|path: deskops/core/models/|path: deskops/models/|g' .sldb/store.yaml
sldb stores build --store .sldb
deskops doctor --root .
Commit con [skip ci]. El CLI deskops de esta máquina ya está reinstalado.
