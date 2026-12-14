"""Authentication, device pairing and rate limiting for the Jarvis gateway.

Two kinds of bearer token are accepted on every protected endpoint:
  * JARVIS_API_TOKEN – the existing shared token (kept so current APK builds keep working).
  * Device tokens   – issued by POST /v1/auth/pair after the owner types JARVIS_PAIRING_CODE
                      in the app once. Random, stored only as SHA-256 hashes, expire, revocable.
If neither JARVIS_API_TOKEN nor JARVIS_PAIRING_CODE is configured, every protected request is
refused (fail closed).
"""
from __future__ import annotations

import hashlib
import hmac
import os
import secrets
import threading
import time
from collections import defaultdict, deque

from fastapi import Header, HTTPException, Request

from store import Store

DEVICE_TOKEN_DAYS = int(os.getenv("JARVIS_DEVICE_TOKEN_DAYS", "30"))
RATE_LIMIT_PER_MIN = int(os.getenv("JARVIS_RATE_LIMIT_PER_MIN", "30"))
PAIR_ATTEMPTS_PER_HOUR = 5


def _hash(token: str) -> str:
    return hashlib.sha256(token.encode()).hexdigest()


class RateLimiter:
    """Sliding-window limiter, in memory. Good enough for one gateway instance."""

    def __init__(self, limit: int, window_s: float):
        self.limit = limit
        self.window = window_s
        self.hits: dict[str, deque] = defaultdict(deque)
        self.lock = threading.Lock()

    def allow(self, key: str) -> bool:
        now = time.monotonic()
        with self.lock:
            q = self.hits[key]
            while q and now - q[0] > self.window:
                q.popleft()
            if len(q) >= self.limit:
                return False
            q.append(now)
            return True


class Auth:
    def __init__(self, store: Store):
        self.store = store
        self.requests = RateLimiter(RATE_LIMIT_PER_MIN, 60)
        self.pairing = RateLimiter(PAIR_ATTEMPTS_PER_HOUR, 3600)

    @staticmethod
    def static_token() -> str:
        return os.getenv("JARVIS_API_TOKEN", "")

    @staticmethod
    def pairing_code() -> str:
        return os.getenv("JARVIS_PAIRING_CODE", "")

    def configured(self) -> bool:
        return bool(self.static_token() or self.pairing_code())

    def identify(self, token: str) -> str | None:
        """Return a caller id for a valid token, else None."""
        static = self.static_token()
        if static and hmac.compare_digest(token.encode(), static.encode()):
            return "static"
        device = self.store.find_device(_hash(token))
        if device:
            return f"device:{device}"
        return None

    def pair(self, code: str, device_name: str, client_ip: str) -> dict:
        if not self.pairing.allow(f"pair:{client_ip}"):
            raise HTTPException(status_code=429, detail="Too many pairing attempts. Try again later.")
        expected = self.pairing_code()
        if not expected or len(expected) < 8:
            raise HTTPException(status_code=503, detail="Pairing is not configured on the server.")
        if not hmac.compare_digest(code.encode(), expected.encode()):
            raise HTTPException(status_code=401, detail="Invalid pairing code.")
        token = secrets.token_urlsafe(32)
        device_id = secrets.token_hex(8)
        expires = time.time() + DEVICE_TOKEN_DAYS * 86400
        self.store.add_device(device_id, _hash(token), device_name, expires)
        return {"device_token": token, "device_id": device_id, "expires_at": int(expires)}

    async def require(self, request: Request, authorization: str | None = Header(default=None)) -> str:
        if not self.configured():
            raise HTTPException(status_code=503, detail="Server authentication is not configured.")
        if not authorization or not authorization.startswith("Bearer "):
            raise HTTPException(status_code=401, detail="Missing bearer token.", headers={"WWW-Authenticate": "Bearer"})
        caller = self.identify(authorization[7:].strip())
        if not caller:
            raise HTTPException(status_code=401, detail="Invalid or expired token.", headers={"WWW-Authenticate": "Bearer"})
        if not self.requests.allow(caller):
            raise HTTPException(status_code=429, detail="Rate limit exceeded. Slow down.")
        return caller
