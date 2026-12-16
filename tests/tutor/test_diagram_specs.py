"""Las specs de arquitectura de `docs/diagrams/specs/*.yml` validan con spec2viz.

spec2viz es una herramienta externa (no una dependencia del paquete): si no
está instalado, el test se salta; `install.sh` hace lo mismo con un aviso.
"""

from __future__ import annotations

import shutil
import subprocess
from pathlib import Path

import pytest

REPO = Path(__file__).resolve().parents[2]
SPECS = sorted((REPO / "docs" / "diagrams" / "specs").glob("*.yml"))
RENDERED = REPO / "docs" / "diagrams" / "rendered"

EXPECTED = {
    "deployment.local-docker.yml",
    "component.kb-agent-runtime.yml",
    "component.knowledge-pack-pipeline.yml",
    "sequence.chat-turn.yml",
    "component.kimun-legos-agent.yml",
    "sequence.kimun-turn.yml",
}


def test_hay_specs_y_salidas_renderizadas() -> None:
    names = {p.name for p in SPECS}
    assert EXPECTED <= names, f"faltan specs: {EXPECTED - names}"
    # Lo que ya no existe no vuelve como spec ni como salida renderizada.
    assert "deployment.modal-runtime.yml" not in names
    assert not (RENDERED / "deployment.modal-runtime.mmd").exists()
    for spec in SPECS:
        assert (RENDERED / spec.with_suffix(".mmd").name).exists(), spec.name


@pytest.mark.skipif(shutil.which("spec2viz") is None, reason="spec2viz no está instalado")
def test_specs_validan_con_spec2viz() -> None:
    assert SPECS, "no hay specs en docs/diagrams/specs"
    result = subprocess.run(
        ["spec2viz", "diagram", "validate", *[str(p) for p in SPECS]],
        capture_output=True,
        text=True,
        timeout=120,
    )
    assert result.returncode == 0, result.stdout + result.stderr
    for spec in SPECS:
        assert f"{spec.name}: OK" in result.stdout
