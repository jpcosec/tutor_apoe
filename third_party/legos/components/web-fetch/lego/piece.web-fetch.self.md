---
id: piece.web-fetch
name: Descarga de páginas web
purpose: Bajar una página http(s) pública y devolverla como markdown, texto o crudo.
responsibilities:
- Invocar con url, format (markdown, text o raw; por defecto markdown) y timeout (30 s por defecto, máximo 120).
- Devolver url (la final, tras redirecciones), status, content-type, content y truncated.
- Convertir el HTML a markdown sin script ni style; respetar el presupuesto de salida y decir dónde queda el texto completo si corta.
- Rechazar antes de conectar los hosts que no son públicos (loopback, redes privadas, link-local, .local), también en cada redirección.
- Reusar una descarga de hace menos de una hora y no bajar más de 5 MB.
does_not:
- Ejecutar JavaScript ni iniciar sesión en sitios.
- Buscar en la web (eso es web.search).
- "Registrar efectos: bajar una página no cambia el mundo."
---

# Descarga de páginas web
