"""Selector de átomos con `kimun search` (BM25 sobre el paquete kimun `apos`).

Se activa con `TUTOR_SELECTOR=kimun`. Cumple el hook `context.selector.Selector`: de la porción
admitida por el ruteador devuelve, en orden, los átomos que `kimun search` puntúa para la
pregunta, y deja sus puntajes (normalizados a 0–1) en `last_scores` para la mesa.

Corre el CLI vendorizado con `bb kimun search …` en la raíz del repo, que necesita `bb` y
haber corrido `bb setup-legos` una vez (ver `docs/agente-kimun-legos.md`). Si algo de eso
falla devuelve None, y el ruteador sigue con su heurística.
"""

from __future__ import annotations

import json
import logging
import shutil
import subprocess
from collections.abc import Callable
from pathlib import Path

log = logging.getLogger(__name__)

#: Raíz del repo: donde está el `bb.edn` con la tarea `kimun`.
REPO_ROOT = Path(__file__).resolve().parents[2]
#: Clase kimun de los átomos: filtra fuera ramas, procedencia y términos de la ontología.
ATOM_CLASS = "apos.onto/KnowledgeAtom"

Runner = Callable[[list[str]], str]


def available(root: Path = REPO_ROOT) -> bool:
    """Hay `bb`, la tarea `kimun` y el espejo de piezas de legos que pide `bb setup-legos`."""
    return bool(shutil.which("bb")) and (root / "bb.edn").is_file() and (root / "components" / "knowledge-read").is_dir()


class KimunSelector:
    """Rerank de la porción admitida con `kimun search`; `full_pool` pide al adaptador el pool
    entero, porque kimun busca sobre toda la base y recortarlo antes por embedding le quitaría
    candidatos."""

    full_pool = True
    kind = "kimun"

    def __init__(self, k: int = 8, *, root: Path = REPO_ROOT, run: Runner | None = None, timeout: float = 60.0) -> None:
        self.k = k
        self.root = root
        self.timeout = timeout
        self._run = run or self._bb
        #: `{ref: puntaje 0–1}` de la última llamada a `select`.
        self.last_scores: dict[str, float] = {}

    def _bb(self, args: list[str]) -> str:
        done = subprocess.run(
            ["bb", "kimun", *args], cwd=self.root, capture_output=True, text=True, timeout=self.timeout, check=False
        )
        return done.stdout

    def hits(self, question: str, n: int) -> list[tuple[str, float]] | None:
        """`[(id, puntaje)]` de `kimun search`, de mayor a menor; None si el CLI falló."""
        try:
            out = self._run(["search", question, "--k", str(n), "--class", ATOM_CLASS])
            data = json.loads(out)
        except (OSError, subprocess.SubprocessError, ValueError) as exc:
            log.warning("kimun search falló: %s", exc)
            return None
        if not isinstance(data, dict) or not data.get("ok"):
            log.warning("kimun search no respondió ok: %s", (data or {}).get("error") if isinstance(data, dict) else data)
            return None
        return [(str(h["id"]), float(h.get("score") or 0.0)) for h in (data.get("data") or {}).get("hits") or [] if h.get("id")]

    def select(self, role: str, question: str, step: str | None, pool: list[tuple[str, str]]) -> list[str] | None:
        """Las refs de `pool` que kimun encuentra, en su orden, máximo `k`; None si kimun no pudo."""
        if not pool:
            return []
        admitted = {ref.rsplit(":", 1)[-1]: ref for ref, _summary in pool}
        found = self.hits(question, max(self.k * 3, len(admitted)))
        if found is None:
            return None
        chosen = [(admitted[i], s) for i, s in found if i in admitted][: self.k]
        top = max((s for _, s in chosen), default=0.0) or 1.0
        self.last_scores = {ref: round(s / top, 4) for ref, s in chosen}
        return [ref for ref, _ in chosen]
