"""Seguridad de la Conversación web: identidad por cookie, CORS y tope diario.

La credencial es la cookie HttpOnly que emite el servidor; mandar otro `user_id` o
un `conversation_id` ajeno no debe dar acceso a la conversación de otro visitante.
"""

from __future__ import annotations

import pytest
from fastapi.testclient import TestClient

from tutor.web import DAILY_LIMIT_MESSAGE, OWNER_COOKIE, create_app


@pytest.fixture(autouse=True)
def _sin_env_de_despliegue(monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.delenv("TUTOR_CORS_ORIGINS", raising=False)
    monkeypatch.delenv("TUTOR_CHAT_DAILY_LIMIT", raising=False)
    monkeypatch.delenv("TUTOR_STATE_DIR", raising=False)
    monkeypatch.setenv("TUTOR_EMBEDDER", "hash")


def _client(kb_root, **kwargs) -> TestClient:
    return TestClient(create_app(kb_root, model="test"), **kwargs)


def _cookies(res) -> str:
    return "; ".join(res.headers.get_list("set-cookie")).lower()


def test_cookie_de_dueno_http_only_presente(kb_root) -> None:
    res = _client(kb_root).get("/api/health")
    assert res.status_code == 200
    cookie = _cookies(res)
    assert f"{OWNER_COOKIE.lower()}=" in cookie
    assert "httponly" in cookie
    assert "samesite=lax" in cookie
    assert "secure" not in cookie  # petición http: sin Secure


def test_cookie_secure_si_peticion_https(kb_root) -> None:
    res = _client(kb_root, base_url="https://127.0.0.1").get("/api/health")
    cookie = _cookies(res)
    assert f"{OWNER_COOKIE.lower()}=" in cookie
    assert "httponly" in cookie
    assert "secure" in cookie


def test_conversacion_ajena_da_404(kb_root) -> None:
    app = create_app(kb_root, model="test")
    dueno = TestClient(app)
    otro = TestClient(app)
    first = dueno.post("/api/chat", json={"message": "¿qué es un esquema en APOS?"}).json()
    cid = first["conversation_id"]

    assert dueno.get(f"/api/conversation/{cid}").status_code == 200
    assert dueno.get(f"/api/turn/{cid}/turn-001").status_code == 200

    # Otro visitante (otra cookie) no lee ni escribe esa conversación.
    assert otro.get(f"/api/conversation/{cid}").status_code == 404
    assert otro.get(f"/api/turn/{cid}/turn-001").status_code == 404
    assert otro.post("/api/chat", json={"message": "me cuelo", "conversation_id": cid}).status_code == 404
    assert otro.get("/api/user/me/conversations").json()["conversations"] == []
    assert otro.get(f"/api/user/{first['user_id']}/conversations").json()["conversations"] == []
    # La conversación del dueño sigue intacta.
    assert [t["turn_id"] for t in dueno.get(f"/api/conversation/{cid}").json()["turns"]] == ["turn-001"]


def test_user_id_del_cuerpo_no_es_credencial(kb_root) -> None:
    client = _client(kb_root)
    res = client.post("/api/chat", json={"message": "¿qué es la acción?", "user_id": "user-ajeno"})
    data = res.json()
    assert data["user_id"] != "user-ajeno"
    # El rótulo devuelto sí lista las propias conversaciones...
    listed = client.get(f"/api/user/{data['user_id']}/conversations").json()["conversations"]
    assert [c["conversation_id"] for c in listed] == [data["conversation_id"]]
    # ...y el secreto de la cookie nunca se expone en las respuestas.
    dueño = client.cookies.get(OWNER_COOKIE)
    assert dueño and dueño not in res.text
    assert dueño not in client.get(f"/api/conversation/{data['conversation_id']}").text
    assert "_owner" not in res.text


def test_cors_rechaza_origen_ajeno_por_defecto(kb_root) -> None:
    res = _client(kb_root).options(
        "/api/chat",
        headers={"Origin": "https://otro.example", "Access-Control-Request-Method": "POST"},
    )
    assert res.headers.get("access-control-allow-origin") != "https://otro.example"
    assert res.headers.get("access-control-allow-origin") != "*"


def test_cors_acepta_origen_configurado(kb_root, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("TUTOR_CORS_ORIGINS", "https://permitido.example, https://otro.example")
    client = _client(kb_root)
    ok = client.options(
        "/api/chat",
        headers={"Origin": "https://permitido.example", "Access-Control-Request-Method": "POST"},
    )
    assert ok.status_code == 200
    assert ok.headers.get("access-control-allow-origin") == "https://permitido.example"
    no = client.options(
        "/api/chat",
        headers={"Origin": "https://no.example", "Access-Control-Request-Method": "POST"},
    )
    assert no.headers.get("access-control-allow-origin") != "https://no.example"


def test_tope_diario_429(kb_root, monkeypatch: pytest.MonkeyPatch) -> None:
    monkeypatch.setenv("TUTOR_CHAT_DAILY_LIMIT", "2")
    app = create_app(kb_root, model="test")
    client = TestClient(app)
    assert client.post("/api/chat", json={"message": "uno"}).status_code == 200
    assert client.post("/api/chat", json={"message": "dos"}).status_code == 200
    third = client.post("/api/chat", json={"message": "tres"})
    assert third.status_code == 429
    assert third.json()["detail"] == DAILY_LIMIT_MESSAGE
    # El tope es por dueño: otro visitante sí puede conversar.
    assert TestClient(app).post("/api/chat", json={"message": "yo también"}).status_code == 200


def test_tope_por_ip_sin_cookie(kb_root, monkeypatch: pytest.MonkeyPatch) -> None:
    """Descartar la cookie para estrenar dueño no salta el tope: la IP también cuenta."""
    monkeypatch.setenv("TUTOR_CHAT_DAILY_LIMIT", "1")
    monkeypatch.setenv("TUTOR_CHAT_DAILY_LIMIT_IP", "3")
    app = create_app(kb_root, model="test")
    codes = [TestClient(app).post("/api/chat", json={"message": f"m{i}"}).status_code for i in range(4)]
    assert codes == [200, 200, 200, 429]


def test_tope_persiste_entre_reinicios(kb_root, monkeypatch: pytest.MonkeyPatch, tmp_path) -> None:
    """Con TUTOR_STATE_DIR, reiniciar el servidor (otra app) no reinicia el tope, y el archivo
    no guarda el secreto de la cookie."""
    monkeypatch.setenv("TUTOR_CHAT_DAILY_LIMIT", "1")
    monkeypatch.setenv("TUTOR_STATE_DIR", str(tmp_path / "estado"))
    first = TestClient(create_app(kb_root, model="test"))
    assert first.post("/api/chat", json={"message": "uno"}).status_code == 200
    secreto = first.cookies.get(OWNER_COOKIE)
    again = TestClient(create_app(kb_root, model="test"))  # "reinicio": app nueva, mismo estado
    again.cookies.set(OWNER_COOKIE, secreto)
    assert again.post("/api/chat", json={"message": "dos"}).status_code == 429
    assert secreto.encode() not in (tmp_path / "estado" / "usage.sqlite").read_bytes()


def test_ledger_borra_dias_viejos(tmp_path) -> None:
    from tutor.usage import UsageLedger

    ledger = UsageLedger(tmp_path / "u.sqlite")
    assert ledger.try_take("2026-01-01", [("owner", "a", 1)])
    assert not ledger.try_take("2026-01-01", [("owner", "a", 1)])
    assert ledger.try_take("2026-01-02", [("owner", "a", 1)])  # día nuevo, cupo nuevo
    import sqlite3

    days = {d for (d,) in sqlite3.connect(tmp_path / "u.sqlite").execute("SELECT day FROM usage")}
    assert days == {"2026-01-02"}
    # todo o nada: si un contador está lleno no se suma al otro
    assert not ledger.try_take("2026-01-02", [("ip", "x", 5), ("owner", "a", 1)])
    assert ledger.try_take("2026-01-02", [("ip", "x", 1)])
