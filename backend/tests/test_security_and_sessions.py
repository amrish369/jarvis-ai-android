import json

import httpx
import pytest
from fastapi.testclient import TestClient

import app as gateway
from providers import Gemini, Groq, ProviderError, Router
from store import Store

TOKEN = "static-test-token-123"
PAIR = "pair-code-98765"


@pytest.fixture
def client(monkeypatch):
    monkeypatch.setenv("JARVIS_API_TOKEN", TOKEN)
    monkeypatch.setenv("JARVIS_PAIRING_CODE", PAIR)
    gateway.auth.requests.hits.clear()
    gateway.auth.pairing.hits.clear()
    return TestClient(gateway.app)


def h(token=TOKEN):
    return {"Authorization": f"Bearer {token}"}


def fake_ai(monkeypatch, *replies):
    queue = list(replies)

    async def _call(messages, validate, max_tokens=500):
        return validate(queue.pop(0)) | {"provider": "fake"}

    monkeypatch.setattr(gateway.router, "json_call", _call)


PROTECTED = [
    ("post", "/v1/command", {"text": "hi"}),
    ("post", "/v1/task", {"text": "hi"}),
    ("post", "/v1/plan", {"text": "hi"}),
    ("post", "/v1/research", {"query": "hello"}),
    ("post", "/v1/task/x/feedback", {"success": True}),
    ("delete", "/v1/task/x", None),
    ("get", "/v1/health", None),
    ("post", "/v1/auth/revoke", None),
]


@pytest.mark.parametrize("method,path,body", PROTECTED)
def test_every_protected_endpoint_rejects_missing_and_wrong_tokens(client, method, path, body):
    kw = {"json": body} if body is not None else {}
    assert getattr(client, method)(path, **kw).status_code == 401
    assert getattr(client, method)(path, headers=h("wrong"), **kw).status_code == 401
    assert getattr(client, method)(path, headers={"Authorization": TOKEN}, **kw).status_code == 401


def test_fails_closed_when_no_auth_configured(monkeypatch):
    monkeypatch.delenv("JARVIS_API_TOKEN", raising=False)
    monkeypatch.delenv("JARVIS_PAIRING_CODE", raising=False)
    r = TestClient(gateway.app).post("/v1/command", json={"text": "hi"}, headers=h("anything"))
    assert r.status_code == 503


def test_valid_token_reaches_endpoint(client, monkeypatch):
    fake_ai(monkeypatch, {"speech_reply": "Opening YouTube.", "action": "launch_app", "params": {"app_name": "YouTube"}})
    r = client.post("/v1/command", json={"text": "youtube kholo"}, headers=h())
    assert r.status_code == 200 and r.json()["action"] == "launch_app"


def test_health_is_public_but_has_no_secrets(client, monkeypatch):
    monkeypatch.setenv("GROQ_API_KEY", "gsk_secret_value")
    body = client.get("/health").text
    assert "gsk_secret_value" not in body and TOKEN not in body


def test_pairing_issues_revocable_device_token(client, monkeypatch):
    assert client.post("/v1/auth/pair", json={"pairing_code": "nope"}).status_code == 401
    r = client.post("/v1/auth/pair", json={"pairing_code": PAIR, "device_name": "M34"})
    assert r.status_code == 200
    device = r.json()["device_token"]
    monkeypatch.delenv("JARVIS_API_TOKEN")  # device token works on its own
    assert client.get("/v1/health", headers=h(device)).status_code == 200
    assert client.post("/v1/auth/revoke", headers=h(device)).status_code == 200
    assert client.get("/v1/health", headers=h(device)).status_code == 401


def test_pairing_is_rate_limited(client):
    codes = [client.post("/v1/auth/pair", json={"pairing_code": "bad"}).status_code for _ in range(7)]
    assert codes[:5] == [401] * 5 and 429 in codes[5:]


def test_request_rate_limit(client, monkeypatch):
    monkeypatch.setattr(gateway.auth.requests, "limit", 3)
    codes = [client.get("/v1/health", headers=h()).status_code for _ in range(4)]
    assert codes == [200, 200, 200, 429]


def test_validation_error_does_not_echo_body(client):
    r = client.post("/v1/command", json={"text": "x", "secret": "leakme"}, headers=h())
    assert r.status_code == 422 and "leakme" not in r.text


def test_task_session_survives_restart_and_is_owner_scoped(client, monkeypatch, tmp_path):
    fake_ai(
        monkeypatch,
        {"speech_reply": "Opening Chrome.", "action": "launch_app", "params": {"app_name": "Chrome"}, "done": False},
        {"speech_reply": "Done.", "action": "none", "params": {}, "done": True},
    )
    sid = client.post("/v1/task", json={"text": "chrome kholo"}, headers=h()).json()["session_id"]
    # Simulate a server restart: a fresh Store on the same database file sees the session.
    fresh = Store(gateway.store.db.execute("PRAGMA database_list").fetchone()[2])
    assert fresh.get_session(sid, "static") is not None
    assert fresh.get_session(sid, "device:someone-else") is None
    r = client.post(f"/v1/task/{sid}/feedback", json={"success": True}, headers=h())
    assert r.json()["status"] == "completed"
    assert gateway.store.get_session(sid, "static") is None  # finished sessions are removed


def test_sessions_expire(tmp_path):
    s = Store(str(tmp_path / "t.db"))
    s.create_session("a", "static", "goal", "hi-IN", [])
    import store as store_mod
    assert s.get_session("a", "static")
    assert s.cleanup(now=__import__("time").time() + store_mod.SESSION_TTL_S + 5) == 1
    assert s.get_session("a", "static") is None


def test_step_limit_stops_task(client, monkeypatch):
    fake_ai(monkeypatch, {"speech_reply": "Step.", "action": "none", "params": {}, "done": False})
    sid = client.post("/v1/task", json={"text": "x"}, headers=h()).json()["session_id"]
    gateway.store.save_session(sid, [], 8)
    r = client.post(f"/v1/task/{sid}/feedback", json={"success": True}, headers=h()).json()
    assert r["status"] == "failed" and r["done"] is True


def test_plan_endpoint_validates_plan(client, monkeypatch):
    fake_ai(monkeypatch, {"speech_reply": "Plan ready.", "plan": [
        {"action": "launch_app", "params": {"app_name": "Chrome"}, "requires_confirmation": False},
        {"action": "open_url", "params": {"url": "https://example.org"}, "requires_confirmation": False},
    ]})
    r = client.post("/v1/plan", json={"text": "website check"}, headers=h())
    assert r.status_code == 200 and len(r.json()["plan"]) == 2


def test_provider_failure_is_generic(client, monkeypatch):
    async def boom(*a, **k):
        raise ProviderError("groq: HTTP 401 key=gsk_abc")

    monkeypatch.setattr(gateway.router, "json_call", boom)
    r = client.post("/v1/command", json={"text": "hi"}, headers=h())
    assert r.status_code == 502 and "gsk_abc" not in r.text


# ── provider routing ───────────────────────────────────────
def _transport(handler):
    return httpx.MockTransport(handler)


def _groq_ok(content):
    return httpx.Response(200, json={"choices": [{"message": {"content": json.dumps(content)}}]})


def _gemini_ok(content):
    return httpx.Response(200, json={"candidates": [{"content": {"parts": [{"text": json.dumps(content)}]}}]})


NONE = {"speech_reply": "ok", "action": "none", "params": {}}


@pytest.mark.anyio
async def test_falls_back_to_gemini_when_groq_fails(monkeypatch):
    monkeypatch.setenv("GROQ_API_KEY", "g")
    monkeypatch.setenv("GEMINI_API_KEY", "m")
    seen = []

    def handler(req):
        seen.append(req.url.host)
        if "groq" in req.url.host:
            return httpx.Response(503)
        assert "key=" not in str(req.url) and req.headers["x-goog-api-key"] == "m"
        return _gemini_ok(NONE)

    r = Router([Groq(), Gemini()], transport=_transport(handler))
    out = await r.json_call([{"role": "user", "content": "x"}], gateway.validate_decision)
    assert out["provider"] == "gemini"
    assert seen.count("api.groq.com") == 2  # one retry on 5xx
    assert r.health()["groq"]["healthy"] is False


@pytest.mark.anyio
async def test_auth_errors_are_not_retried_and_invalid_output_is_rejected(monkeypatch):
    monkeypatch.setenv("GROQ_API_KEY", "g")
    monkeypatch.delenv("GEMINI_API_KEY", raising=False)
    calls = []

    def handler(req):
        calls.append(1)
        return httpx.Response(401)

    with pytest.raises(ProviderError):
        await Router([Groq(), Gemini()], transport=_transport(handler)).json_call([], gateway.validate_decision)
    assert len(calls) == 1

    bad = Router([Groq()], transport=_transport(lambda req: _groq_ok({"speech_reply": "x", "action": "shell", "params": {}})))
    with pytest.raises(ProviderError):
        await bad.json_call([], gateway.validate_decision)


@pytest.mark.anyio
async def test_provider_order_is_configurable(monkeypatch):
    monkeypatch.setenv("GROQ_API_KEY", "g")
    monkeypatch.setenv("GEMINI_API_KEY", "m")
    monkeypatch.setenv("AI_PROVIDER_ORDER", "gemini,groq")
    r = Router([Groq(), Gemini()], transport=_transport(lambda req: _gemini_ok(NONE) if "google" in req.url.host else _groq_ok(NONE)))
    assert (await r.json_call([], gateway.validate_decision))["provider"] == "gemini"


def test_financial_targets_blocked():
    with pytest.raises(ValueError):
        gateway.validate_decision({"speech_reply": "x", "action": "launch_app", "params": {"app_name": "PhonePe"}})
    with pytest.raises(ValueError):
        gateway.validate_decision({"speech_reply": "x", "action": "open_url", "params": {"url": "https://kite.zerodha.com"}})


def test_worker_parity_actions():
    assert gateway.validate_decision({"speech_reply": "x", "action": "research_web", "params": {"query": "IPL schedule"}})
    assert gateway.validate_decision({"speech_reply": "x", "action": "call_contact", "params": {"contact_name": "Mummy"}})
    with pytest.raises(ValueError):
        gateway.validate_decision({"speech_reply": "x", "action": "research_web", "params": {"query": " "}})
