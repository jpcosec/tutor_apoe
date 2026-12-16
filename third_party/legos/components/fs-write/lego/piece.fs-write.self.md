---
id: piece.fs-write
name: Escritura de archivos
purpose: Crear o reemplazar un archivo completo dejando una actividad reversible en Kimun.
responsibilities:
- Invocar con path y content; crea los directorios padres.
- "Escribir siempre vía Kimun (K1) con el id del turno como grupo: dentro de la raíz, y fuera solo bajo una raíz externa declarada en :include/external-roots de kimun.include.edn. Los archivos kimun/ se revalidan antes de escribir; si rompen la evaluación se rechazan sin dejar actividad."
- Exigir haber leído con fs.read en este turno un archivo que ya existe, y que no haya cambiado desde esa lectura.
- "Devolver en effect el id de la actividad que Kimun registró (vacío si el contenido no cambió); effect.undo lo revierte."
does_not:
- Escribir sin dejar registro.
- Pisar cambios hechos por otros desde la lectura.
---

# Escritura de archivos

