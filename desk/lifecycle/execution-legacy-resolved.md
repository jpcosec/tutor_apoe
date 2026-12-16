---
source_id: RitualDoc:ritual-execution
target_id: RitualDoc:ritual-execution
relation_type: legacy-resolved
condition: 'status = "resolved" or status = "closed" or status = "done" or status = "complete" or status = "cancelled" or status = "superseded" or status = "deferred" or status = "candidate"'
attributes:
  sets: {}
  terminal: true
  manual: true
---

# Legacy resolved

## Notes

A task resolved before the lifecycle existed (a resolved-family or drawer status, with an empty history) is retired from any ritual: it keeps its status and the closing commit removes it, with a reason and a commit ref as evidence. The edge is manual: only `deskops closeout retire` takes it; plain `deskops advance` never does.
