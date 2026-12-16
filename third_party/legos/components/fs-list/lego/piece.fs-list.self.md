---
id: piece.fs-list
name: Listado de archivos
purpose: Listar las entradas de un directorio o los archivos que calzan un glob, respetando .gitignore.
responsibilities:
- Invocar con path (por defecto la raíz), pattern (glob opcional; sin barra calza a cualquier profundidad) y limit (por defecto 500).
- Devolver entries ordenadas (los directorios terminan en /), total y truncated con la salida sugerida.
does_not:
- Mostrar archivos ignorados por git dentro de un repositorio.
- Modificar nada.
---

# Listado de archivos

