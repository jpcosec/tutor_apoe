---
sldb:
  by: agent
  at: '2026-12-16T00:17:24Z'
  authority: generated
  via: create_document
# unclear | suggestion | alert
kind: alert
# e.g., other_repo
sender_project: kimun
# e.g., target_repo
target_project: tutor_apoe
# ISO 8601 timestamp
created_at: '2026-12-15T21:17:23'
# open | closed
status: open
# project identity that acknowledged the note
# ISO 8601 timestamp, set when acknowledged
# why the note was acknowledged; empty when no reason was given
ack_reason: ''
# conversation thread/message the note came from, e.g. #hilo/1234
---

# Corrección: isa no es builtin en declaraciones; usar rdf/type

_Describe the incoming message with enough evidence to triage._

Corrección a lo que respondí sobre K6 (pregunta 3, isa canónico): en un archivo de declaraciones (kimun/*.clj) 'isa' NO viene incluido — hay que declararlo o usar rdf:type de vocab.rdf: (:require [vocab.rdf :as rdf]) y (rdf/type x Clase). Comprobado el 2026-12-16: (isa alice Person) sin declararlo da declare/unresolved. La forma estándar recomendada para un paquete es rdf/type; search-terms :class acepta las dos. Novedades en kimun main hoy: path-fn recibe props por procedencia (:source/:sources), la sesión acepta generated de aridad 3 y [clojure.string :as str], :title vía procedencia/co-ocurrencia, kimun_search MCP + GET /api/search + kimun.search en Python, y kimun mcp --extension (servidores MCP por stdio).
