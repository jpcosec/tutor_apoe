---
id: piece.effect-undo
name: Deshacer efectos
purpose: Revertir una escritura o un turno entero con el revert de Kimun (K1).
responsibilities:
- Invocar con effect (id de la actividad que devolvió una escritura) o execution (id del turno, el grupo de sus escrituras); devolver undone con los ids revertidos.
- Revertir en orden inverso (el último primero); lo ya revertido responde status already-reverted sin escribir.
- "Negarse a pisar cambios posteriores: si el archivo ya no coincide con el estado que dejó la actividad, falla con conflict y el diff, sin escribir nada."
- Registrar el propio revert como actividad, de modo que también se puede deshacer, y borrar los directorios que quedaron vacíos.
does_not:
- Pisar trabajo ajeno.
- Deshacer lecturas ni consultas web, que no son escrituras.
---

# Deshacer efectos
