---
id: piece.fs-read
name: Lectura de archivos
purpose: Leer un archivo de texto con líneas numeradas y devolver su hash para poder editarlo después.
responsibilities:
- Invocar con path (relativo a la raíz, absoluto o ~), offset (por defecto 1) y limit (por defecto 2000).
- "Devolver content como 'N: línea', lines [primera última], total y hash (sha256 que fs.edit y fs.write exigen)."
- "Respetar el presupuesto de salida (2000 líneas, 50 000 bytes, 500 caracteres por línea): si corta, truncated trae la llamada siguiente ('Use offset=N to continue') y la ruta del texto completo en runs/agent-dev/out."
- Si el archivo no existe, sugerir hasta 3 nombres parecidos del mismo directorio; si es un directorio, listarlo.
does_not:
- Leer archivos binarios.
- Modificar nada.
- "Registrar efectos: leer no cambia el mundo."
---

# Lectura de archivos

