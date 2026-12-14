"""SQLite persistence for task sessions and paired devices (survives restarts)."""
from __future__ import annotations

import json
import os
import sqlite3
import threading
import time
from pathlib import Path

SESSION_TTL_S = int(os.getenv("JARVIS_SESSION_TTL_MIN", "15")) * 60


class Store:
    def __init__(self, path: str | None = None):
        path = path or os.getenv("JARVIS_DB_PATH") or str(Path(__file__).parent / "data" / "jarvis.db")
        if path != ":memory:":
            Path(path).parent.mkdir(parents=True, exist_ok=True)
        self.db = sqlite3.connect(path, check_same_thread=False)
        self.lock = threading.Lock()
        with self.lock, self.db:
            self.db.executescript(
                """
                PRAGMA journal_mode=WAL;
                CREATE TABLE IF NOT EXISTS sessions (
                  id TEXT PRIMARY KEY, owner TEXT NOT NULL, goal TEXT NOT NULL, language TEXT NOT NULL,
                  messages TEXT NOT NULL, steps INTEGER NOT NULL, created REAL NOT NULL, updated REAL NOT NULL
                );
                CREATE TABLE IF NOT EXISTS devices (
                  id TEXT PRIMARY KEY, token_hash TEXT UNIQUE NOT NULL, name TEXT NOT NULL,
                  created REAL NOT NULL, expires REAL NOT NULL, revoked INTEGER NOT NULL DEFAULT 0
                );
                """
            )

    # ── sessions ───────────────────────────────────────────
    def cleanup(self, now: float | None = None) -> int:
        now = now or time.time()
        with self.lock, self.db:
            cur = self.db.execute("DELETE FROM sessions WHERE updated < ?", (now - SESSION_TTL_S,))
            self.db.execute("DELETE FROM devices WHERE expires < ? OR revoked = 1", (now - 86400,))
            return cur.rowcount

    def create_session(self, sid: str, owner: str, goal: str, language: str, messages: list) -> None:
        now = time.time()
        with self.lock, self.db:
            self.db.execute(
                "INSERT INTO sessions VALUES (?,?,?,?,?,?,?,?)",
                (sid, owner, goal, language, json.dumps(messages), 1, now, now),
            )

    def get_session(self, sid: str, owner: str) -> dict | None:
        with self.lock:
            row = self.db.execute(
                "SELECT goal, language, messages, steps, updated FROM sessions WHERE id=? AND owner=?", (sid, owner)
            ).fetchone()
        if not row or time.time() - row[4] > SESSION_TTL_S:
            return None
        return {"goal": row[0], "language": row[1], "messages": json.loads(row[2]), "steps": row[3]}

    def save_session(self, sid: str, messages: list, steps: int) -> None:
        with self.lock, self.db:
            self.db.execute(
                "UPDATE sessions SET messages=?, steps=?, updated=? WHERE id=?",
                (json.dumps(messages), steps, time.time(), sid),
            )

    def delete_session(self, sid: str, owner: str) -> bool:
        with self.lock, self.db:
            return self.db.execute("DELETE FROM sessions WHERE id=? AND owner=?", (sid, owner)).rowcount > 0

    def count_sessions(self) -> int:
        with self.lock:
            return self.db.execute("SELECT COUNT(*) FROM sessions").fetchone()[0]

    # ── devices ────────────────────────────────────────────
    def add_device(self, device_id: str, token_hash: str, name: str, expires: float) -> None:
        with self.lock, self.db:
            self.db.execute(
                "INSERT INTO devices (id, token_hash, name, created, expires) VALUES (?,?,?,?,?)",
                (device_id, token_hash, name[:60], time.time(), expires),
            )

    def find_device(self, token_hash: str) -> str | None:
        with self.lock:
            row = self.db.execute(
                "SELECT id FROM devices WHERE token_hash=? AND revoked=0 AND expires>?", (token_hash, time.time())
            ).fetchone()
        return row[0] if row else None

    def revoke_device(self, device_id: str) -> bool:
        with self.lock, self.db:
            return self.db.execute("UPDATE devices SET revoked=1 WHERE id=?", (device_id,)).rowcount > 0
