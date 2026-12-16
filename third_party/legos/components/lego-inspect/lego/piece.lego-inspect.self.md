---
id: piece.lego-inspect
name: Desencapsular un lego
purpose: Mostrar cómo está hecho un lego y por qué, para poder operar sobre él o reconstruirlo en otro plano.
responsibilities:
- 'Invocar con piece, el id de la pieza (p. ej. piece.web-quote).'
- 'Devolver declaration (capability, puertos, efectos, implements, pruebas de cierre) y, si es un lego compuesto, steps (cada paso con su piece, bindings y el why que lo justifica) y reflection (reflection.md completo: necesidad, abstracción, evidencia, predicción).'
- 'Si es un lego de código devolver component, la carpeta de componente que lo implementa.'
does_not:
- Modificar nada ni dejar efectos.
- Inspeccionar piezas que no están declaradas.
---

# Desencapsulación

El camino inverso de lego.encapsulate: del objeto a sus pasos y al porqué de cada uno.
