"""AI provider routing: ordered providers, timeouts, one retry, automatic fallback, health."""
from __future__ import annotations

import json
import logging
import os
import time
from typing import Any, Callable

import httpx

log = logging.getLogger("jarvis.providers")

TIMEOUT_S = float(os.getenv("AI_TIMEOUT_S", "20"))
COOLDOWN_S = 60  # skip a provider for this long after it fails


class ProviderError(Exception):
    pass


class Provider:
    name = "base"

    def __init__(self):
        self.last_error: str | None = None
        self.last_ok: float | None = None
        self.down_until = 0.0

    def configured(self) -> bool:
        raise NotImplementedError

    def model(self) -> str:
        raise NotImplementedError

    async def complete(self, client: httpx.AsyncClient, messages: list, max_tokens: int) -> str:
        raise NotImplementedError

    def status(self) -> dict:
        return {
            "configured": self.configured(),
            "model": self.model(),
            "healthy": self.configured() and time.time() >= self.down_until,
            "last_error": self.last_error,
            "last_ok": int(self.last_ok) if self.last_ok else None,
        }


class Groq(Provider):
    name = "groq"
    url = "https://api.groq.com/openai/v1/chat/completions"

    def configured(self) -> bool:
        return bool(os.getenv("GROQ_API_KEY"))

    def model(self) -> str:
        return os.getenv("GROQ_MODEL", "llama-3.3-70b-versatile")

    async def complete(self, client, messages, max_tokens):
        r = await client.post(
            self.url,
            headers={"Authorization": f"Bearer {os.getenv('GROQ_API_KEY')}"},
            json={
                "model": self.model(),
                "temperature": 0.2,
                "max_tokens": max_tokens,
                "response_format": {"type": "json_object"},
                "messages": messages,
            },
        )
        r.raise_for_status()
        return r.json()["choices"][0]["message"]["content"]


class Gemini(Provider):
    name = "gemini"

    def configured(self) -> bool:
        return bool(os.getenv("GEMINI_API_KEY"))

    def model(self) -> str:
        return os.getenv("GEMINI_MODEL", "gemini-2.0-flash")

    async def complete(self, client, messages, max_tokens):
        system = "\n".join(m["content"] for m in messages if m["role"] == "system")
        contents = [
            {"role": "user" if m["role"] == "user" else "model", "parts": [{"text": m["content"]}]}
            for m in messages
            if m["role"] != "system"
        ]
        body: dict[str, Any] = {
            "contents": contents,
            "generationConfig": {"temperature": 0.2, "maxOutputTokens": max_tokens, "responseMimeType": "application/json"},
        }
        if system:
            body["systemInstruction"] = {"parts": [{"text": system}]}
        # Key goes in a header, never in the URL (URLs end up in logs).
        r = await client.post(
            f"https://generativelanguage.googleapis.com/v1beta/models/{self.model()}:generateContent",
            headers={"x-goog-api-key": os.getenv("GEMINI_API_KEY", "")},
            json=body,
        )
        r.raise_for_status()
        return r.json()["candidates"][0]["content"]["parts"][0]["text"]


class Router:
    def __init__(self, providers: list[Provider] | None = None, transport: httpx.AsyncBaseTransport | None = None):
        self.providers = {p.name: p for p in (providers or [Groq(), Gemini()])}
        self.transport = transport

    def order(self) -> list[Provider]:
        wanted = [n.strip() for n in os.getenv("AI_PROVIDER_ORDER", "groq,gemini").split(",") if n.strip()]
        ordered = [self.providers[n] for n in wanted if n in self.providers]
        ordered += [p for p in self.providers.values() if p not in ordered]
        return [p for p in ordered if p.configured()]

    def health(self) -> dict:
        return {name: p.status() for name, p in self.providers.items()}

    async def json_call(self, messages: list, validate: Callable[[Any], dict], max_tokens: int = 500) -> dict:
        """Try each healthy provider (then cooling-down ones); retry once on timeout/5xx/bad JSON."""
        providers = self.order()
        if not providers:
            raise ProviderError("No AI provider configured")
        now = time.time()
        providers.sort(key=lambda p: p.down_until > now)
        errors = []
        async with httpx.AsyncClient(timeout=TIMEOUT_S, transport=self.transport) as client:
            for p in providers:
                for attempt in range(2):
                    try:
                        raw = await p.complete(client, messages, max_tokens)
                        result = validate(json.loads(raw))
                        p.last_ok, p.last_error, p.down_until = time.time(), None, 0.0
                        result["provider"] = p.name
                        return result
                    except httpx.HTTPStatusError as e:
                        code = e.response.status_code
                        p.last_error = f"HTTP {code}"
                        if code < 500 and code != 429:
                            break  # auth/bad request: retrying won't help
                    except (httpx.TimeoutException, httpx.TransportError):
                        p.last_error = "timeout/network"
                    except (ValueError, KeyError, IndexError, TypeError) as e:
                        p.last_error = f"invalid output: {str(e)[:80]}"
                    log.warning("provider %s attempt %d failed: %s", p.name, attempt + 1, p.last_error)
                p.down_until = time.time() + COOLDOWN_S
                errors.append(f"{p.name}: {p.last_error}")
        raise ProviderError("; ".join(errors))
