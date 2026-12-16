# Kimun vendorizado

Copia pinneada del repo `jpcosec/kimun` (licencia MIT), hecha como en legos
(`third_party/kimun` de legos, VENDORED.md y su tarea `bb vendor-update`): los
`components/*/src` que lista `projects/kimun/deps.edn`, `resources/` (sin
`git-sha`) y el adaptador semántico `adapters/semantic/` (Python: rdflib,
pySHACL, owlrl, pyoxigraph; sin `tests/`). A diferencia de legos, acá también
van `bases/{cli,http,mcp}/src`: el tutor corre el CLI `kimun` vendorizado
(`declare generate`, `pkg check`, `search`, `models`), no solo la librería.
No van `bases/` de tests ni ningún `test/`.

- Origen: copia local en `/mnt/ssd/proyectos/upla/deps/kimun` (git, público).
- Commit: `167ff8618d0ab92a6da0b306a6b2eb9d17d08a72` (pin `167ff861`, 2026-12-15),
  «fix(errors): query family stays deliberate-70; docs: SERVE-4 detail».
- Extraído el 2026-12-15 con
  `git -C ~/proyectos/kimun archive 167ff861 | tar -x -C /tmp/kimun-arch && bb vendor-update /tmp/kimun-arch`
  y copiado a este directorio. Este primer commit es la copia tal cual;
  cualquier adaptación va en un commit posterior.
- `deps.edn` y `bb.edn` de este directorio los genera `bb vendor-update` de la
  raíz de este repo (paths de lo copiado).
- El venv del adaptador (`adapters/semantic/.venv`, ignorado por git) se crea
  con `bb semantic-env` de Kimun (uv) o el paso equivalente; sin él,
  `validate-shapes` responde `:semantic/unavailable`.

## Pod tree-sitter (no versionado)

El binario `pod-kimun-treesitter` no se versiona (es compilado, por
plataforma). Kimun lo busca en este orden: `$KIMUN_POD`, la caché
`~/.kimun/pods/<versión>/<plataforma>/`, el build de desarrollo
`pods/treesitter/target/release/` del checkout y el bundle junto a `bb`.
Se obtiene así:

- Instalación desde red (la vía soportada para quien vendoriza):
  `kimun pod install` (`kimun.ops.interface.pod/install-pod!`), que lo deja
  en `~/.kimun/pods/2.0.0-alpha.2/linux-amd64/`.
- Build local desde el checkout de Kimun: `cargo build --release` en
  `pods/treesitter/` (tarea `bb pod` de ese repo); en esta máquina quedó en
  `/mnt/ssd/proyectos/upla/deps/kimun/pods/treesitter/target/release/pod-kimun-treesitter`
  y se usa con `KIMUN_POD=<esa ruta>` (la tarea `bb kimun` de este repo también
  prueba `$KIMUN_SRC/pods/…` y `../../deps/kimun/pods/…` / `../../../deps/kimun/pods/…`
  relativos a este checkout si no hay `KIMUN_POD` ni caché).

Sin pod, Kimun no lee Markdown (`:markdown/parser-unavailable`) y
`declare generate`/`search` no ven los átomos.

## Actualizar el pin

Desde la raíz de este repo (el origen es un directorio con Kimun limpio,
argumento o `KIMUN_SRC`, por defecto `../kimun`):

```bash
git -C /mnt/ssd/proyectos/upla/deps/kimun archive --prefix=kimun-<sha-corto>/ <sha> | tar -x -C /tmp
bb vendor-update /tmp/kimun-<sha-corto>
```

Después anotar el sha nuevo acá arriba.
