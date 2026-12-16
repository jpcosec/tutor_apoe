---
name: resolved-by
direction: directed
cardinality: many_to_many
axis: HOW
source_types:
- RitualDoc
target_types:
- RitualDoc
condition: ''
---

# Resolved by

## Description

The task's work already entered the history (for example through a PR): it is resolved from any ritual, with a reason, a commit ref and the tests its type declares as evidence. The edge is manual: only `deskops closeout resolved-by` takes it; plain `deskops advance` never does. It is described in the closeout ritual.
