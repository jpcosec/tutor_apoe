"""Contador de uso diario de la Conversación (`TUTOR_CHAT_DAILY_LIMIT[_IP]`).

En memoria por defecto (uso local). Con `TUTOR_STATE_DIR` definido, persiste en
`<dir>/usage.sqlite`, así reiniciar el servidor no reinicia el tope. Solo guarda claves
derivadas (el rótulo con hash del dueño y la IP), nunca el secreto de la cookie, y borra
los días anteriores al registrar uno nuevo.
"""

from __future__ import annotations

import os
import sqlite3
import threading
from pathlib import Path


class UsageLedger:
    """Cuenta turnos por `(tipo, clave, día)`; `try_take` reserva uno en cada contador o ninguno."""

    def __init__(self, path: Path | None = None) -> None:
        self.path = path
        self._lock = threading.Lock()
        self._memory: dict[tuple[str, str, str], int] = {}
        if path is not None:
            path.parent.mkdir(parents=True, exist_ok=True)
            with self._db() as db:
                db.execute("CREATE TABLE IF NOT EXISTS usage (kind TEXT, key TEXT, day TEXT, n INTEGER, PRIMARY KEY (kind, key, day))")

    @classmethod
    def from_env(cls) -> UsageLedger:
        state_dir = os.environ.get("TUTOR_STATE_DIR", "").strip()
        return cls(Path(state_dir) / "usage.sqlite" if state_dir else None)

    def _db(self) -> sqlite3.Connection:
        assert self.path is not None
        return sqlite3.connect(self.path)

    def try_take(self, day: str, counters: list[tuple[str, str, int]]) -> bool:
        """Suma 1 a cada contador `(tipo, clave, tope)` del día si ninguno llegó a su tope;
        devuelve False (sin sumar nada) si alguno ya está lleno."""
        with self._lock:
            if self.path is None:
                return self._take_memory(day, counters)
            with self._db() as db:
                db.execute("DELETE FROM usage WHERE day < ?", (day,))
                used = [
                    (db.execute("SELECT n FROM usage WHERE kind=? AND key=? AND day=?", (kind, key, day)).fetchone() or (0,))[0]
                    for kind, key, _cap in counters
                ]
                if any(n >= cap for n, (_k, _key, cap) in zip(used, counters)):
                    return False
                for kind, key, _cap in counters:
                    db.execute(
                        "INSERT INTO usage (kind, key, day, n) VALUES (?, ?, ?, 1) "
                        "ON CONFLICT(kind, key, day) DO UPDATE SET n = n + 1",
                        (kind, key, day),
                    )
                return True

    def _take_memory(self, day: str, counters: list[tuple[str, str, int]]) -> bool:
        if any(self._memory.get((kind, key, day), 0) >= cap for kind, key, cap in counters):
            return False
        for kind, key, _cap in counters:
            self._memory[(kind, key, day)] = self._memory.get((kind, key, day), 0) + 1
        return True
