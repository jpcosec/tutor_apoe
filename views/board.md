---
id: board
name: board
nodes: []
relations: []
direction: both
notation: ''
layout: {}
params: []
sections:
- key: board
  select:
    path_glob: desk/tasks/Board.md
  fields:
  - tasks
  - pills
  edges:
  - relation: tasks
    direction: out
    as: tasks
  - relation: pills
    direction: out
    as: pills
  group_by: ''
  group_order: []
  rules: []
  transitions: null
- key: tasks
  select:
    model: TaskDoc
    path_glob: desk/tasks/**/*.md
  fields:
  - id
  - title
  - status
  - current_node
  - task_type
  - phase
  - closeout_evidence
  - pills__effective
  - atoms__effective
  - references__effective
  - tags__effective
  edges:
  - relation: pills
    direction: out
    as: pills
  - relation: atoms
    direction: out
    as: atoms
  - relation: tasks
    direction: in
    as: boards
  group_by: current_node
  group_order:
  - ritual-execution
  - ritual-testing
  - ritual-closeout
  rules: []
  transitions:
    from_field: current_node
    relation:
    - task_hands_to_testing
    - task_hands_to_closeout
    - task_returns_to_execution
    - task_completes
    from_model: RitualDoc
- key: pills
  select:
    model: PillDoc
  fields:
  - id
  - title
  - what
  - when
  - how_not
  edges: []
  group_by: ''
  group_order: []
  rules: []
  transitions: null
- key: atoms
  select:
    model: AtomDoc
  fields:
  - id
  - title
  - five_wh_one_plus
  - answer
  edges: []
  group_by: ''
  group_order: []
  rules: []
  transitions: null
- key: evidence
  select:
    model: ReviewDoc
    where: kind = "evidence"
  fields:
  - id
  - fact
  - verdict
  - subject
  - subject__anchor_state
  edges: []
  group_by: ''
  group_order: []
  rules: []
  transitions: null
---

# Board del desk

## Description

Tareas del Board por nodo del ciclo de vida (contrato de docs/deskops-ui.md, vista board). deskops view board la proyecta al contrato. La evidencia de cierre de cada tarjeta son sus recibos `evidence` (los que lee la regla de cierre); la vista previa de `closeout verify` queda en la vista de tarea. Los gates de cada tarjeta son las transiciones que sldb evalúa en la sección (`holding`, `blocked`, `waiting`) y las pills, átomos, referencias y tags heredados salen de `__effective` (`__inherits__` de TaskDoc): el board no lee ninguna tarea en Python.