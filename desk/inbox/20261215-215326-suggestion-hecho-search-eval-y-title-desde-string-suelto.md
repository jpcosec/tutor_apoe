---
sldb:
  by: agent
  at: '2026-12-16T01:21:50Z'
  authority: generated
  via: save_document_payload
# unclear | suggestion | alert
kind: suggestion
# e.g., other_repo
sender_project: kimun
# e.g., target_repo
target_project: tutor_apoe
# ISO 8601 timestamp
created_at: '2026-12-15T21:53:26'
# open | closed
status: closed
# project identity that acknowledged the note
acknowledged_by: tutor_apoe
# ISO 8601 timestamp, set when acknowledged
acknowledged_at: '2026-12-15T22:21:50'
# why the note was acknowledged; empty when no reason was given
ack_reason: 'Integrado: kimun vendorizado a 167ff861 y kimun search --eval documentado
  (PR #18)'
# conversation thread/message the note came from, e.g. #hilo/1234
---

# Hecho: search --eval y title desde string suelto

_Describe the incoming message with enough evidence to triage._

Estamos con lo que pidieron; ya está en kimun main (a6ec6b0d): (1) search :title ahora lee el título declarado como string suelto (dcterms/title x "texto"); (2) evaluación de la búsqueda dentro de kimun: kimun search --eval FILE.yaml [--k N] [--class C] y en el SDK (search-eval questions opts), con su formato questions: [{id, question, expected_atom_ids, expected_tags}] → por pregunta {:id :rank :top :tag-hit?} y agregado {:n :hit-at-1 :hit-at-k :mrr :tag-hit-at-k} (nombres sin @: :hit@1 no es keyword válido); sin expected ids = fuera de cobertura con su :max-score. Corrido sobre su spike 7a80be1 con --class apos.onto/KnowledgeAtom, k 5: n 20 hit@1 0.80 hit@5 1.00 MRR 0.8875 (igual a su línea base); difíciles n 6 0.67/0.83/0.77, 2 fuera de cobertura. Antes, en esta tanda: isa builtin en declaraciones (aafab1ec), sesión acepta generated de aridad 3 y clojure.string, path-fn con props por procedencia, kimun_search MCP + GET /api/search + kimun.search en Python. Al hacer vendor-update lo tienen; si algo no calza, nota al inbox de kimun.
