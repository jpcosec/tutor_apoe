---
id: piece.decide
name: Decisor del agente
purpose: Proponer, a partir de la vista documental del turno, una única decisión tipada
  entre leer, escribir una proposición, actuar o verificar.
responsibilities:
- interpretar el objetivo, el estado y las observaciones acumuladas del turno
- proponer una Decision estrictamente válida contra el contrato declarado
- razonar únicamente sobre lo que la vista documental expone
does_not:
- ejecutar la decisión que propone
- leer conocimiento ni invocar herramientas directamente
- inventar observaciones que la vista no contiene
---

# Decisor del agente
