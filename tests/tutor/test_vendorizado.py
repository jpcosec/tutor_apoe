"""Guardas de las librerías vendorizadas (kimun y legos en third_party/).

`bb setup-legos` espeja piezas de legos en `components/<pieza>` sin seguimiento: kimun
no lee rutas gitignoreadas, así que el espejo no puede ir en .gitignore. Estas guardas
impiden que ese espejo, o cualquier otra copia de legos, termine commiteado fuera de
third_party/legos.
"""

from __future__ import annotations

import subprocess
from pathlib import Path

import pytest

REPO = Path(__file__).resolve().parents[2]
PROPIOS = {"apos-explore"}


def _tracked(*paths: str) -> list[str]:
    try:
        out = subprocess.run(
            ["git", "ls-files", "--", *paths], cwd=REPO, check=True, capture_output=True, text=True
        ).stdout
    except (OSError, subprocess.CalledProcessError):
        pytest.skip("sin checkout git (p. ej. en la imagen de Docker)")
    return [line for line in out.splitlines() if line]


def test_components_versionados_son_solo_piezas_propias() -> None:
    piezas = {p.split("/")[1] for p in _tracked("components")}
    legos = {p.name for p in (REPO / "third_party" / "legos" / "components").iterdir() if p.is_dir()}
    assert piezas <= PROPIOS, f"piezas de legos commiteadas en components/: {sorted(piezas - PROPIOS)}"
    assert not (PROPIOS & legos), "una pieza propia choca con un nombre de legos"


def test_vendorizados_traen_su_origen() -> None:
    if not (REPO / "third_party" / "legos").is_dir():
        pytest.skip("sin third_party/ (p. ej. en la imagen de Docker)")
    for lib in ("kimun", "legos"):
        origen = REPO / "third_party" / lib / "ORIGEN.md"
        assert origen.is_file(), f"falta {origen.relative_to(REPO)}"
        assert "Commit" in origen.read_text(encoding="utf-8")


def test_legos_vendorizado_sin_secretos_ni_corridas() -> None:
    malos = [p for p in _tracked("third_party/legos") if "/runs/" in f"/{p}" or p.endswith(".env")]
    assert not malos, malos
