---
id: inbox
name: inbox
nodes: []
relations: []
direction: both
notation: ''
layout: {}
params: []
sections:
- key: notes
  select:
    model: InboxNoteDoc
    path_glob: desk/inbox/*.md
  fields:
  - kind
  - title
  - sender_project
  - target_project
  - status
  - acknowledged_by
  - acknowledged_at
  - body
  edges: []
  group_by: ''
  group_order: []
  rules: []
  transitions: null
---

# Inbox del desk

## Description

Las notas del inbox (`desk/inbox/`), trackeadas como InboxNoteDoc al escribirse. deskops view inbox la proyecta al contrato de docs/deskops-ui.md; la revisión de cada nota (sha256 de sus bytes) es la guarda de sus acciones.