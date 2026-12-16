---
name: superseded
direction: directed
cardinality: many_to_many
axis: HOW
source_types:
- RitualDoc
target_types:
- RitualDoc
condition: ''
---

# Superseded

## Description

The task's subject no longer exists: it is superseded from any ritual, with a reason and a resolvable ref as evidence instead of the usual gates. The edge is manual: only `deskops closeout supersede` takes it; plain `deskops advance` never does.
