# Legos vendorizado

Copia pinneada del repo `jpcosec/legos` (privado, sin licencia; JP autorizó
esta vendorización: tutor_apoe pasará a privado y legos será público),
extraída de un commit con `git archive` como la de kimun en
`../kimun/ORIGEN.md`. Es la parte de librería de legos: todos los
`components/*` (src, lego, test, deps.edn), `bases/eval/src`,
`kimun/packages/legos/{onto,docs}` y `kimun/machine.clj`, más los
`deps.edn`/`bb.edn` de la raíz tal cual venían en ese commit.

No se copia: `runs/`, `.env` (ni `.env.example`), el `third_party/kimun` de
legos (este repo usa el kimun vendorizado en `third_party/kimun/`, ver
`../kimun/ORIGEN.md`), las demás bases (`agent-cli`, `chat`, `web`,
`docs-build`), `kimun/agents.clj` y `kimun/packages/legos/cli` (los agentes
del tutor se declaran en `kimun/agents.clj` de la raíz de este repo),
`desk/`, `docs/`, `projects/`, `resources/`, `legos/` (documentos de
conocimiento de legos), `development/` y `source/`.

- Origen: copia local en `/mnt/ssd/proyectos/upla/deps/legos` (git).
- Commit: `2fadf7cc67057fd3368f0b24810599bca5711dcb` (pin `2fadf7c`,
  2026-12-15), «feat: bb eval usa --effort medium por defecto».
- Extraído el 2026-12-15 con
  `git -C /mnt/ssd/proyectos/upla/deps/legos archive --prefix=legos-2fadf7c/ 2fadf7c | tar -x -C /tmp`
  y copiado a este directorio. Este primer commit es la copia tal cual; la
  adaptación (apuntar al kimun vendorizado del tutor en vez del de legos,
  rutas relativas en `deps.edn`/`bb.edn` de este repo) va en el commit
  siguiente.

Actualizar el pin: repetir la extracción desde un `git archive` del commit
nuevo sobre una carpeta limpia, copiar las mismas rutas de arriba, revisar
que no entren `runs/` ni `.env`, y anotar el sha nuevo en esta nota.
