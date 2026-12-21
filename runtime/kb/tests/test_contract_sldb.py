"""Conductas de sldb de las que el módulo depende (spec 01 §8.1): si sldb cambia, esto falla primero."""

from __future__ import annotations

from collections.abc import Callable
from pathlib import Path

import pytest

from sldb.api import check_edges, load_runtime_documents

from make_fixture import FIXTURES, Doc, KbSpec, minimal, relation_doc, relation_type


def test_semantica_se_fusiona_por_mro(minimal_root: Path) -> None:
    docs = load_runtime_documents(minimal_root / ".sldb", str(FIXTURES))
    special = next(d for d in docs if d.name == "nota-b")

    assert "type.knowledge.note" in special.semantic_tags  # heredado de Note


def test_c1_carga_omite_un_modelo_no_importable_si_se_pide(build_kb: Callable[[KbSpec], Path], monkeypatch: pytest.MonkeyPatch) -> None:
    root = build_kb(minimal())
    import minimal_models

    monkeypatch.delattr(minimal_models, "Tool")
    result = load_runtime_documents(root / ".sldb", str(FIXTURES), on_invalid="skip")

    assert "tool-x" not in {d.name for d in result.documents}


def test_c4_check_edges_comprueba_cardinalidad(build_kb: Callable[[KbSpec], Path]) -> None:
    spec = minimal()
    one = {**relation_type("unico"), "cardinality": "one_to_one"}
    spec.docs += [
        Doc("RelationTypeDoc", "kgdb/relation_types/unico.md", one),
        relation_doc("Note:nota-a", "SpecialNote:nota-b", "unico"),
        relation_doc("Note:nota-a", "Note:nota-a", "unico"),
    ]

    report = check_edges(build_kb(spec) / ".sldb", include_linked=False)

    assert report.errors
