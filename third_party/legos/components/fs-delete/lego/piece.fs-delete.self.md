---
id: piece.fs-delete
name: Borrado de archivos
purpose: Borrar un archivo dejando su contenido recuperable en la actividad de Kimun.
responsibilities:
- Invocar con path.
- "Borrar vía Kimun (K1): la actividad guarda el contenido y su id sale en effect, para que effect.undo lo restaure."
does_not:
- Borrar sin dejar registro.
- Borrar directorios.
---

# Borrado de archivos

