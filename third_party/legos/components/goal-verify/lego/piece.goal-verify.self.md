---
id: piece.goal-verify
name: Verificador de objetivo del agente
purpose: Evaluar de forma independiente si un candidato satisface los criterios del
  objetivo y las ejecuciones requeridas, a partir de las observaciones del turno.
responsibilities:
- evaluar cada criterio declarado del objetivo contra el candidato propuesto
- exigir una ejecución exitosa por cada herramienta requerida por el objetivo
- reportar un Reports con un CheckReport por criterio u obligación evaluada
does_not:
- proponer el candidato que verifica
- aceptar una cita no leída en esta ejecución como fundamento
- modificar el candidato o las observaciones que recibe
---

# Verificador de objetivo del agente
