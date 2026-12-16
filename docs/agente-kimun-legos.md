# El tutor como proyecto kimun con su agente sobre legos

El tutor es un proyecto kimun (`kimun/packages/apos/{onto,docs}`, que genera
`kbs/apos-kimun/` desde `desk/atoms/`) y declara su agente en este repo:
`agent.tutor-apos` en `kimun/agents.clj`, compuesto con piezas de legos
(`decide`, `knowledge-read`, `goal-verify`, `explain-compose`) y la pieza
propia `piece.apos-explore` (`components/apos-explore/`), que explora con la
búsqueda de kimun (`search-terms`, K6) filtrada a
`apos.onto/KnowledgeAtom`. Es solo lectura: sin `knowledge-write`, sin
`can-write` y sin piezas `fs-*`.

## Dependencias: kimun vendorizado, legos por ruta local

- **kimun** va vendorizado en `third_party/kimun/` (pin en su `ORIGEN.md`;
  `bb vendor-update [DIR]` lo refresca desde un origen limpio). `bb.edn` y
  `deps.edn` lo referencian con ruta relativa. El pod tree-sitter compilado
  no se versiona: ver `third_party/kimun/ORIGEN.md` (`$KIMUN_POD`, caché
  `~/.kimun/pods/…` con `kimun pod install`, o build local en el checkout).
- **legos** es privado y este repo es público: **no** se vendoriza. Se usa
  como librería Clojure (`legos.<componente>.interface`) por una ruta local
  configurable, en este orden: variable `LEGOS_ROOT`, else el archivo no
  versionado `.legos-root` (una línea con la ruta), else el default
  `/mnt/ssd/proyectos/upla/deps/legos`. `deps.edn` trae ese default en su
  alias `:legos` (para editores/JVM); las tareas `bb` resuelven la ruta en
  tiempo de ejecución y pueden correr contra otro checkout sin tocar
  archivos versionados.

## Preparación local (una vez, o al mover legos)

```bash
bb setup-legos    # espeja las piezas de legos que usa el agente, enlaza
                  # kimun/packages/legos y kimun/machine.clj, y genera
                  # kimun.lock.edn (no versionado)
bb check-agent    # sin modelo: mundo + registry + apos-explore + knowledge-read
bb test-apos-explore
```

Dos cosas que conviene saber del espejo local:

- `bb setup-legos` espeja `components/{knowledge-read,decide,goal-verify,explain-compose}`
  por **hardlinks** desde legos (si el filesystem no los permite, copiar
  cambiando `cp -al` por `cp -a`). No alcanza un symlink: el grafo de kimun
  no desciende directorios enlazados, y tampoco lee rutas gitignoreadas
  (los SelfDoc de las piezas llegarían invisibles y el registry falla L17).
  Por eso esas rutas **no** están en `.gitignore`: el espejo queda como
  untracked local. **Nunca commitear `components/<piezas de legos>`**:
  legos es privado; al commitear, agregar solo `components/apos-explore/`
  (y nunca `git add -A`).
- `kimun.lock.edn` se genera (no se versiona) porque las rutas de legos son
  locales a cada máquina; pinnea las 4 piezas de legos, `legos/onto`,
  `legos/docs` y la pieza propia `legos.lego/apos-explore`.

## Comandos

```bash
bb generate-check                       # kimun declare generate --check (315/315)
bb pkg                                  # kimun pkg check (con setup-legos hecho)
bb kimun search encapsulation --class apos.onto/KnowledgeAtom --k 3
bb eval --provider deepseek --model deepseek-flash            # eval completa (28 tareas)
bb eval --provider deepseek --model deepseek-flash --tasks kimun/eval/tasks.edn
```

La eval vive en `kimun/eval/tasks.edn` (portada de
`benchmarks/apos_questions{,_hard}.yaml`): en cobertura exige citas leídas
(`cited_and_read`); fuera de cobertura (h07/h08) exige abstención sin
citas. El modelo se elige por la clave disponible: orden de
`legos.providers` (`anthropic`, `openrouter`, `google`, `deepseek`) contra
env/`.env`/`~/.pi/agent/auth.json`; en robocop2 la única disponible es
deepseek, de ahí `--provider deepseek --model deepseek-flash`.
Los records de cada corrida quedan en `runs/records/` (gitignoreado).

## Límites conocidos

- La raíz del mundo es este repo: `can-read "own"` abre también las
  declaraciones de legos cargadas en el grafo, no solo APOS (la proyección
  por clase de la KB Python no tiene equivalente en legos todavía). La
  pieza `apos-explore` sí filtra por clase.
- `expected_tags` y las métricas hit@k/MRR/medida de groundedness no son
  nativas de la eval de legos: se derivan offline desde los records contra
  los YAML de `benchmarks/`.
