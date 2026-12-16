---
id: piece.fork
name: Delegacion a un sub-turno
purpose: Delegar un sub-objetivo a un turno hijo del mismo agente y devolver al padre solo un resumen determinista, nunca el trace del hijo.
responsibilities:
- correr el turno hijo sobre el mismo registry con profundidad acotada
- comprimir el resultado en meta, respuesta, referencias leidas y escritas, rechazos y pasos
- persistir el trace crudo como record y el resumen como proposiciones fork-* en el grafo
does_not:
- mostrar al padre los eventos del hijo
- exceder la profundidad maxima de anidamiento
- decidir que sub-objetivo delegar; solo ejecuta el recibido
---

# Delegacion a un sub-turno
