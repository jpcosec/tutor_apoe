---
name: legacy-resolved
direction: directed
cardinality: many_to_many
axis: HOW
source_types:
- RitualDoc
target_types:
- RitualDoc
condition: ''
---

# Legacy resolved

## Description

A task resolved before the lifecycle existed (a resolved-family or drawer status, with an empty history) is retired from any ritual: it keeps its status and the closing commit removes it, with a reason and a commit ref as evidence. The edge is manual: only `deskops closeout retire` takes it; plain `deskops advance` never does.
