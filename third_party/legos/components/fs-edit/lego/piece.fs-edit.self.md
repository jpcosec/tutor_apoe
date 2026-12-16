---
id: piece.fs-edit
name: Edición exacta de archivos
purpose: Reemplazar fragmentos de un archivo existente sin reescribirlo entero.
responsibilities:
- Invocar con path y edits [{old new}] (replace-all opcional); cada old se busca en el original.
- Delegar la edición en edit-file! de Kimun (coincidencia exacta y, si no, con líneas recortadas, espacios normalizados, indentación flexible o comillas tipográficas; atómica).
- Exigir que old sea único (o replace-all), que los spans no se solapen y que old no esté vacío ni sea igual a new.
- Reparar argumentos mal formados (edits como texto JSON, un objeto suelto, old y new al tope) y conservar CRLF.
- Devolver un diff corto, el número de reemplazos, el matcher que usó cada edit (matchers) y el id de la actividad de Kimun que dejó la escritura (en effect).
does_not:
- Crear archivos nuevos (para eso fs.write).
- Editar un archivo sin haberlo leído en el turno.
---

# Edición exacta de archivos

