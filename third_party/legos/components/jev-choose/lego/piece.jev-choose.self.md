---
id: piece.jev-choose
name: Decisor acotado Jev
purpose: Evaluar preguntas Choice, Score y Noul con evidencia probabilística tipada.
responsibilities:
- recibir estado y una pregunta con su tipo y rúbrica
- consultar Jev mediante el contrato oficial
- devolver respuesta tipada, distribución y criterio de aceptación
does_not:
- inventar opciones
- convertir un Score o Noul en una opción inventada
- conceder permisos o mutar el grafo directamente
---

# Decisor acotado Jev
