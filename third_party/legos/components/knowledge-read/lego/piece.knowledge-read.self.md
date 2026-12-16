---
id: piece.knowledge-read
name: Lectura de conocimiento del agente
purpose: Resolver una referencia de conocimiento dentro de los grants efectivos del
  agente y reportar el valor leído o el issue de lectura.
responsibilities:
- resolver la referencia declarada contra el backend de conocimiento del agente
- reportar el issue de lectura como valor del puerto de salida, nunca como falla
  de la pieza
- no ampliar el alcance de lectura más allá de la proyección del agente
does_not:
- escribir conocimiento
- inventar un valor cuando la lectura falla
- decidir qué leer; sólo ejecuta la referencia recibida
---

# Lectura de conocimiento del agente
