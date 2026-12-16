---
id: piece.fs-grep
name: Búsqueda en archivos
purpose: Buscar un patrón con el grep de Kimun (Clojure puro, respeta .gitignore, salta binarios) y devolver las coincidencias como path, line y text.
responsibilities:
- Invocar con pattern (regex) y opcionalmente path, glob, ignore-case, literal, context y limit (por defecto 100).
- Devolver matches [{path line text}] con líneas cortadas a 500 caracteres, count y truncated si hay más.
does_not:
- Modificar nada.
- Interpretar los resultados.
---

# Búsqueda en archivos

