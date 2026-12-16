"""Selector `kimun search` (`TUTOR_SELECTOR=kimun`): contrato del hook y caída a heurística."""

from __future__ import annotations

import json

import pytest

from tutor import agent, eval as tutor_eval
from tutor.selector_kimun import KimunSelector, available

POOL = [("KnowledgeAtom:atom-a", "A"), ("KnowledgeAtom:atom-b", "B"), ("KnowledgeAtom:atom-c", "C")]


def _fake(hits: list[dict], ok: bool = True):
    calls: list[list[str]] = []

    def run(args: list[str]) -> str:
        calls.append(args)
        return json.dumps({"ok": ok, "data": {"hits": hits}, "error": None if ok else {"type": "x"}})

    return run, calls


def test_elige_del_pool_en_el_orden_de_kimun_y_normaliza_puntajes() -> None:
    run, calls = _fake([{"id": "atom-c", "score": 8.0}, {"id": "atom-fuera", "score": 7.0}, {"id": "atom-a", "score": 4.0}])
    selector = KimunSelector(k=2, run=run)
    assert selector.select("tutor", "¿qué?", None, POOL) == ["KnowledgeAtom:atom-c", "KnowledgeAtom:atom-a"]
    assert selector.last_scores == {"KnowledgeAtom:atom-c": 1.0, "KnowledgeAtom:atom-a": 0.5}
    assert calls[0][:2] == ["search", "¿qué?"] and "--class" in calls[0]


@pytest.mark.parametrize("out", ["no es json", json.dumps({"ok": False, "error": {"type": "declare/unknown-context"}})])
def test_si_kimun_falla_devuelve_none(out: str) -> None:
    assert KimunSelector(run=lambda _args: out).select("tutor", "q", None, POOL) is None


def test_pool_vacio_no_llama_a_kimun() -> None:
    run, calls = _fake([])
    assert KimunSelector(run=run).select("tutor", "q", None, []) == [] and not calls


def test_sin_bb_cae_a_heuristica(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv(agent.SELECTOR_ENV, "kimun")
    monkeypatch.setattr("tutor.selector_kimun.shutil.which", lambda _name: None)
    assert agent.default_selector() is None
    assert tutor_eval.resolve_selector("kimun", 8) == (None, "heuristic")


def test_la_mesa_registra_el_selector_kimun(kb) -> None:
    ids = [d.name for d in kb.by_model("KnowledgeAtom")][:3]
    run, _ = _fake([{"id": i, "score": 5.0 - n} for n, i in enumerate(ids)])
    mesa = agent.build_context(kb, "¿Qué es una acción?", selector=KimunSelector(k=3, run=run), k=3)
    assert {"type": "selector", "detail": "kimun"} in mesa["reasoning_log"]
    chosen = [i["atom_id"] for i in mesa["items"] if i.get("role") == "llm"]
    assert chosen and chosen == [i for i in ids if i in chosen]  # los de kimun, en su orden
    assert tutor_eval.mesa_nouls(mesa)["selector"] == "kimun"


@pytest.mark.skipif(not available(), reason="sin bb o sin `bb setup-legos`")
def test_kimun_search_real_encuentra_la_accion() -> None:
    hits = KimunSelector().hits("¿Qué es una acción en APOS?", 5)
    assert hits and any("action" in i for i, _ in hits[:2])
