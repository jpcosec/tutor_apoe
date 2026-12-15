---
source_id: RitualDoc:ritual-execution
target_id: RitualDoc:ritual-execution
relation_type: resolved-by
condition: ''
attributes:
  sets:
    status: resolved
  terminal: true
  manual: true
---

# Resolved by

## Notes

The task's work already entered the history (for example through a PR): it is resolved from any ritual, with a reason, a commit ref and the tests its type declares as evidence. The edge is manual: only `deskops closeout resolved-by` takes it; plain `deskops advance` never does. It is described in the closeout ritual.
