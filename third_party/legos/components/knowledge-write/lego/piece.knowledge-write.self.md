---
id: piece.knowledge-write
name: Escritura de conocimiento del agente
purpose: Ejecutar una escritura sobre el grafo dentro de los permisos efectivos y devolver su resultado.
responsibilities:
- Afirmar una proposición del grafo persistiéndola como declaración en kimun/<contexto>.clj con assert! de Kimun (K5), de modo que sobrevive a reload!, git la versiona y effect.undo (del turno o de la actividad) la revierte con revert!.
- Aplicar los permisos de escritura del agente y del llamador.
- Registrar errores como observaciones para permitir corregir la solicitud.
does_not:
- Ampliar permisos.
- Escribir otra cosa que la declaración de la proposición afirmada (y siempre por el embudo de Kimun).
- Inventar una escritura exitosa.
---

# Escritura de conocimiento del agente
