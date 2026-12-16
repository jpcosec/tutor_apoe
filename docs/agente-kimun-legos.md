# El tutor como proyecto kimun con su agente sobre legos

El tutor es un proyecto kimun (`kimun/packages/apos/{onto,docs}`, que genera
`kbs/apos-kimun/` desde `desk/atoms/`) y declara su agente en este repo:
`agent.tutor-apos` en `kimun/agents.clj`, compuesto con piezas de legos
(`decide`, `knowledge-read`, `goal-verify`, `explain-compose`) y la pieza
propia `piece.apos-explore` (`components/apos-explore/`), que explora con la
búsqueda de kimun (`search-terms`, K6) filtrada a
`apos.onto/KnowledgeAtom`. Es solo lectura: sin `knowledge-write`, sin
`can-write` y sin piezas `fs-*`.

## Dependencias: kimun y legos vendorizados

- **kimun** va vendorizado en `third_party/kimun/` (pin en su `ORIGEN.md`;
  `bb vendor-update [DIR]` lo refresca desde un origen limpio). **legos**
  va vendorizado en `third_party/legos/` (pin en su `ORIGEN.md`; `bb
  vendor-update-legos [DIR]` lo refresca; sin `runs/`, sin `.env` y sin el
  kimun que legos tenía vendorizado adentro: usa el kimun vendorizado de
  este repo). `bb.edn` y `deps.edn` referencian ambas con rutas relativas
  a `third_party/`. El pod tree-sitter compilado no se versiona: ver
  `third_party/kimun/ORIGEN.md` (`$KIMUN_POD`, caché `~/.kimun/pods/…` con
  `kimun pod install`, o build local en el checkout).
- Para desarrollar contra un checkout externo de legos, las tareas `bb`
  aceptan `LEGOS_ROOT` (default `third_party/legos`) y `deps.edn` se puede
  anteponer con `-Sdeps`; no hace falta tocar archivos versionados.

## Preparación local (una vez, o al actualizar el pin de legos)

```bash
bb setup-legos    # espeja las piezas de legos que usa el agente desde
                  # third_party/legos, enlaza kimun/packages/legos y
                  # kimun/machine.clj, y regenera kimun.lock.edn (versionado)
bb check-agent    # sin modelo: mundo + registry + apos-explore + knowledge-read
bb test-apos-explore
```

Dos cosas que conviene saber del espejo local:

- `bb setup-legos` espeja `components/{knowledge-read,decide,goal-verify,explain-compose}`
  por **hardlinks** desde `third_party/legos` (si el filesystem no los
  permite, copiar cambiando `cp -al` por `cp -a`). No alcanza un symlink:
  el grafo de kimun no desciende directorios enlazados, y tampoco lee
  rutas gitignoreadas (los SelfDoc de las piezas llegarían invisibles y el
  registry falla L17). Por eso esas rutas **no** están en `.gitignore`: el
  espejo queda como untracked local y la copia versionada es
  `third_party/legos`. **Nunca commitear el espejo** (duplicaría legos):
  al commitear, agregar solo `components/apos-explore/` (y nunca
  `git add -A`).
- `kimun.lock.edn` sí se versiona: pinnea, con rutas relativas dentro del
  repo, las 4 piezas de legos que usa el agente, `legos/onto`, `legos/docs`
  y la pieza propia `legos.lego/apos-explore`.

## Comandos

```bash
bb generate-check                       # kimun declare generate --check (315/315)
bb pkg                                  # kimun pkg check (con setup-legos hecho)
bb kimun search encapsulation --class apos.onto/KnowledgeAtom --k 3
bb kimun search --eval benchmarks/apos_questions.yaml --k 5 --class apos.onto/KnowledgeAtom   # recuperación sin modelo
bb eval --provider deepseek --model deepseek-flash --tasks kimun/eval/tasks.edn   # eval completa (28 tareas)
```

La eval vive en `kimun/eval/tasks.edn` (portada de
`benchmarks/apos_questions{,_hard}.yaml`): en cobertura exige citas leídas
(`cited_and_read`); fuera de cobertura (h07/h08) exige abstención sin
citas. El modelo se elige por la clave disponible: orden de
`legos.providers` (`anthropic`, `openrouter`, `google`, `deepseek`) contra
env/`.env`/`~/.pi/agent/auth.json`; en robocop2 la única disponible es
deepseek, de ahí `--provider deepseek --model deepseek-flash`.
Los records de cada corrida quedan en `runs/records/` (gitignoreado).

La recuperación sola (sin modelo) se mide con `kimun search --eval` sobre los mismos
YAML de `benchmarks/`: devuelve por pregunta el rank del primer átomo esperado y un
agregado `{n hit-at-1 hit-at-k mrr tag-hit-at-k}`. Con kimun `167ff861`, k=5:
principal n=20 → 0,80 / 1,00 / MRR 0,885; difíciles con átomo esperado n=6 →
0,67 / 0,83 / MRR 0,77 (las 2 fuera de cobertura se reportan con su score máximo).
Como referencia, el selector Python actual (`benchmarks/results.json`): heurístico
0,45 / 0,80 / 0,58 y embeddings 0,75 / 0,85 / 0,79 en el principal.

## La Conversación de `tutor web` con `kimun search`

Sin pasar al agente de legos, `tutor web` (y `tutor eval run`) puede elegir los átomos de cada
turno con `kimun search` en vez de la heurística: `TUTOR_SELECTOR=kimun` o
`tutor eval run --selector kimun`. Lo hace `src/tutor/selector_kimun.py`, que llama a
`bb kimun search` sobre la porción admitida por el ruteador; la mesa registra
`selector: kimun`. Necesita `bb` y haber corrido `bb setup-legos`; si falta algo, o kimun
falla en un turno, sigue con la heurística. Cada turno suma unos 3–4 s de `bb`.

Sobre las 20 preguntas de `benchmarks/apos_questions.yaml`, con `--model test --k 5`:

| Selector | hit@1 | hit@5 | MRR | tag_hit@5 |
|---|---|---|---|---|
| heurística | 0,75 | 0,80 | 0,775 | 0,85 |
| kimun | 0,80 | 1,00 | 0,8875 | 1,00 |

## Límites conocidos

- La raíz del mundo es este repo: `can-read "own"` abre también las
  declaraciones de legos cargadas en el grafo, no solo APOS (la proyección
  por clase de la KB Python no tiene equivalente en legos todavía). La
  pieza `apos-explore` sí filtra por clase.
- `expected_tags` y las métricas hit@k/MRR/medida de groundedness no son
  nativas de la eval de legos: se derivan offline desde los records contra
  los YAML de `benchmarks/`.
