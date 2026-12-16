---
id: piece.web-search
name: Búsqueda en la web
purpose: Buscar en la web con Exa y devolver título, url y fragmento de cada resultado.
responsibilities:
- Invocar con query, num-results (por defecto 8) y max-chars (por defecto 10000 entre todos los fragmentos).
- Devolver results [{title url snippet}], en el orden del buscador.
- Usar EXA_API_KEY del entorno si existe; sin clave, el servidor MCP público de Exa.
does_not:
- Bajar el contenido completo de una página (eso es web.fetch).
- Juzgar si un resultado es confiable.
- "Registrar efectos: buscar no cambia el mundo."
---

# Búsqueda en la web
