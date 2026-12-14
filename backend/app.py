"""Jarvis / AMRISH AI command gateway (FastAPI).

Every /v1 endpoint except /v1/auth/pair requires a bearer token (see security.py).
Sessions and paired devices live in SQLite (store.py), so they survive restarts.
"""
import html as html_lib
import json
import logging
import re
import uuid
from typing import Any, Literal, Optional
from urllib.parse import quote_plus, urlparse

import httpx
from fastapi import Depends, FastAPI, HTTPException, Request
from fastapi.exceptions import RequestValidationError
from fastapi.responses import JSONResponse
from pydantic import BaseModel, ConfigDict, Field

from providers import ProviderError, Router
from security import Auth
from store import Store

logging.basicConfig(level=logging.INFO)
log = logging.getLogger("jarvis")

MAX_STEPS = 8

app = FastAPI(title="Jarvis AI Command Gateway", version="2.0.0", docs_url=None, redoc_url=None, openapi_url=None)
# No CORS middleware on purpose: the only client is the Android app, never a browser page.

store = Store()
auth = Auth(store)
router = Router()
require_auth = auth.require


@app.exception_handler(RequestValidationError)
async def _bad_request(_req: Request, _exc: RequestValidationError):
    # Do not echo the submitted body back.
    return JSONResponse(status_code=422, content={"detail": "Invalid request body."})


SYSTEM_PROMPT = """
You are AMRISH AI (Ultron Voice OS), the owner's personal Android assistant.
Personality: confident, calm, precise, slightly witty; never robotic. Reply in the user's language
(Hindi, Hinglish or English). Address the owner respectfully. Say what you are about to do before
important actions. If something failed, say so plainly - never claim success you have not seen.
Ask a question only when essential information is missing (e.g. WhatsApp recipient or message text).
Never pretend to have data or apps you were not given.
You are careful and act one step at a time.
The user gives a high-level goal. You plan and execute one action at a time.

Allowed actions: launch_app, open_dialer, call_contact, click_text, type_text, tap_xy, global_action, open_url, research_web, none.
For current facts, news or prices use research_web with params.query. call_contact only opens the dialer for a named contact; never place calls silently.
Allowed global_type: HOME, BACK, RECENTS, NOTIFICATIONS, QUICK_SETTINGS, POWER_DIALOG.

Screen summary format you will receive:
- App: package name
- Clickable: buttons and tappable labels with [click] prefix
- Editable: text fields with [edit] prefix
- Texts: other visible text
Always prefer exact labels from the Clickable list for click_text action.

Special instructions for common apps:
- WhatsApp: For "photo khol", "image open", "ye photo" look for image or media in Clickable.
  For "share karo" or "share" click Share or share icon.
  For "delete karo" or "delete" click Delete or trash.
  For sending message use type_text then click Send.
- Gallery / Photos: Click on image thumbnails or "Open" labels.
- Browser / Chrome: Use click_text for buttons and links visible in summary.
- YouTube: Prefer click on video titles or search field.

Return exactly one JSON object:
{
  "speech_reply": "short response in user's language",
  "action": "none",
  "params": { ... },
  "done": false,
  "reason": "why this step"
}

Rules:
- Return JSON only. No markdown.
- Set done=true only when the original goal is fully completed or impossible.
- Choose none + done=true for informational answers or when confirmation is needed.
- Never infer coordinates. Use tap_xy only if user gave exact numbers.
- Prefer click_text with exact visible labels from the Clickable list.
- Prefer launch_app with app_name for most apps.
- open_dialer only opens the dialer, never places a call.
- Do not send messages, make payments, delete data, or change security settings without clear explicit instruction.
- If previous action failed, try a different approach or stop.
- Keep speech_reply concise.
- Maximum 8 steps per task.
"""

PLAN_PROMPT = SYSTEM_PROMPT + """
PLAN MODE: instead of one action, return the whole plan as
{"speech_reply": "...", "plan": [{"action": "...", "params": {...}, "requires_confirmation": true|false}]}
with 1 to 8 steps. click_text, type_text and tap_xy steps must have requires_confirmation=true.
"""


class TaskStartRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    text: str = Field(min_length=1, max_length=1500)
    language: Literal["hi-IN", "en-IN"] = "hi-IN"


class FeedbackRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    success: bool
    error: Optional[str] = Field(None, max_length=500)
    screen_summary: Optional[str] = Field(None, max_length=2000)


class ResearchRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    query: str = Field(min_length=2, max_length=1000)
    language: Literal["hi-IN", "en-IN"] = "hi-IN"
    history: list[dict[str, str]] = Field(default_factory=list, max_length=8)


class PairRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    pairing_code: str = Field(min_length=1, max_length=200)
    device_name: str = Field("Android", min_length=1, max_length=60)


# ── action validation ──────────────────────────────────────
ALLOWED_GLOBAL = {"HOME", "BACK", "RECENTS", "NOTIFICATIONS", "QUICK_SETTINGS", "POWER_DIALOG"}
# action -> (allowed params, required params)
ACTION_PARAMS: dict[str, tuple[set, set]] = {
    "none": (set(), set()),
    "launch_app": ({"app_name", "package"}, set()),
    "open_dialer": ({"phone_number"}, set()),
    "click_text": ({"target_text"}, {"target_text"}),
    "type_text": ({"input_text"}, {"input_text"}),
    "tap_xy": ({"x", "y"}, {"x", "y"}),
    "global_action": ({"global_type"}, {"global_type"}),
    "open_url": ({"url"}, {"url"}),
    # Same actions the live Cloudflare Worker and the Android app already support.
    "call_contact": ({"contact_name"}, {"contact_name"}),
    "research_web": ({"query"}, {"query"}),
}
ALLOWED_ACTIONS = set(ACTION_PARAMS)
FINANCE_HINTS = ("bank", "banking", "upi", "phonepe", "paytm", "gpay", "wallet", "trading", "broker",
                 "investment", "demat", "stock", "zerodha", "groww", "upstox", "angelone", "bhim", "mobikwik")


def _is_financial(text: str) -> bool:
    t = text.lower()
    return any(h in t for h in FINANCE_HINTS)


def _safe_https_url(raw: Any) -> bool:
    if not isinstance(raw, str) or len(raw) > 2000:
        return False
    try:
        parsed = urlparse(raw)
    except ValueError:
        return False
    host = (parsed.hostname or "").lower().rstrip(".")
    return (
        parsed.scheme == "https"
        and bool(host)
        and not _is_financial(host)
        and parsed.username is None
        and parsed.password is None
    )


def validate_action(action: Any, params: Any) -> dict:
    if action not in ALLOWED_ACTIONS:
        raise ValueError("Unsupported action")
    if not isinstance(params, dict):
        raise ValueError("params must be an object")
    allowed, required = ACTION_PARAMS[action]
    if set(params) - allowed:
        raise ValueError("Unexpected action parameters")
    if required - set(params):
        raise ValueError("Missing action parameters")
    for key, value in params.items():
        if key in ("x", "y"):
            if type(value) is not int or not 0 <= value <= 10000:
                raise ValueError("Invalid coordinates")
        elif not isinstance(value, str) or len(value) > 4000:
            raise ValueError("Parameters must be strings")
    if action == "launch_app":
        target = (params.get("app_name", "") + " " + params.get("package", "")).strip()
        if not target:
            raise ValueError("App target is required")
        if _is_financial(target):
            raise ValueError("Financial apps are blocked")
    if action == "click_text" and not params["target_text"].strip():
        raise ValueError("Target text is required")
    if action == "global_action" and params["global_type"] not in ALLOWED_GLOBAL:
        raise ValueError("Unsupported global action")
    if action == "open_url" and not _safe_https_url(params["url"]):
        raise ValueError("Unsafe URL")
    if action in ("call_contact", "research_web") and len(next(iter(params.values())).strip()) < 2:
        raise ValueError("Target is required")
    if action == "open_dialer" and "phone_number" in params and not re.fullmatch(r"[0-9+*#\- ]{0,20}", params["phone_number"]):
        raise ValueError("Invalid phone number")
    return params


def validate_decision(data: Any) -> dict:
    if not isinstance(data, dict):
        raise ValueError("Response must be an object")
    required = {"speech_reply", "action", "params"}
    if not required.issubset(data):
        raise ValueError("Missing required keys")
    if set(data) - required - {"done", "reason", "session_id", "status"}:
        raise ValueError("Unexpected response keys")
    if not isinstance(data["speech_reply"], str) or len(data["speech_reply"]) > 500:
        raise ValueError("Invalid speech_reply")
    params = validate_action(data["action"], data.get("params", {}))
    done = data.get("done", True)
    if not isinstance(done, bool):
        raise ValueError("done must be boolean")
    return {
        "speech_reply": data["speech_reply"],
        "action": data["action"],
        "params": params,
        "done": done,
        "reason": str(data.get("reason", ""))[:300],
    }


def validate_plan(data: Any) -> dict:
    if not isinstance(data, dict) or "speech_reply" not in data or "plan" not in data:
        raise ValueError("Invalid plan envelope")
    speech, steps = data["speech_reply"], data["plan"]
    if not isinstance(speech, str) or len(speech) > 500:
        raise ValueError("Invalid speech_reply")
    if not isinstance(steps, list) or not 1 <= len(steps) <= MAX_STEPS:
        raise ValueError("Plan must contain 1 to 8 steps")
    validated = []
    for step in steps:
        if not isinstance(step, dict) or set(step) - {"action", "params", "requires_confirmation"}:
            raise ValueError("Invalid plan step")
        action, params = step.get("action"), step.get("params", {})
        confirm = step.get("requires_confirmation", False)
        if not isinstance(confirm, bool):
            raise ValueError("requires_confirmation must be boolean")
        validate_action(action, params)
        if action in {"click_text", "type_text", "tap_xy"} and not confirm:
            raise ValueError("This action requires confirmation")
        validated.append({"action": action, "params": params, "requires_confirmation": confirm})
    return {"speech_reply": speech, "plan": validated}


def validate_answer(data: Any) -> dict:
    if not isinstance(data, dict):
        raise ValueError("Response must be an object")
    answer = data.get("answer") or data.get("speech_reply")
    if not isinstance(answer, str) or not answer.strip():
        raise ValueError("Missing answer")
    return {"answer": answer[:7000]}


async def ask_ai(messages: list, validate, max_tokens: int = 500) -> dict:
    try:
        return await router.json_call(messages, validate, max_tokens)
    except ProviderError as e:
        log.error("AI providers failed: %s", e)
        raise HTTPException(status_code=502, detail="AI providers are unavailable right now. Please try again.")


# ── endpoints ──────────────────────────────────────────────
@app.get("/health")
async def health():
    # Public, but reveals no secrets: only whether providers are configured/healthy.
    store.cleanup()
    return {
        "status": "ok",
        "auth_configured": auth.configured(),
        "providers": {n: {k: v for k, v in s.items() if k != "last_error"} for n, s in router.health().items()},
    }


@app.get("/v1/health")
async def health_detail(_caller: str = Depends(require_auth)):
    return {"status": "ok", "providers": router.health(), "active_sessions": store.count_sessions()}


@app.post("/v1/auth/pair")
async def pair(req: PairRequest, request: Request):
    ip = request.client.host if request.client else "unknown"
    return auth.pair(req.pairing_code, req.device_name, ip)


@app.post("/v1/auth/revoke")
async def revoke(caller: str = Depends(require_auth)):
    if not caller.startswith("device:"):
        raise HTTPException(status_code=400, detail="Only device tokens can be revoked.")
    store.revoke_device(caller.split(":", 1)[1])
    return {"revoked": True}


@app.post("/v1/task")
async def start_task(req: TaskStartRequest, caller: str = Depends(require_auth)):
    store.cleanup()
    messages = [
        {"role": "system", "content": SYSTEM_PROMPT},
        {"role": "user", "content": f"Language: {req.language}\nGoal: {req.text}"},
    ]
    decision = await ask_ai(messages, validate_decision)
    session_id = str(uuid.uuid4())
    store.create_session(session_id, caller, req.text, req.language,
                         messages + [{"role": "assistant", "content": json.dumps(decision)}])
    return {"session_id": session_id, "status": "completed" if decision["done"] else "in_progress", **decision}


@app.post("/v1/task/{session_id}/feedback")
async def task_feedback(session_id: str, req: FeedbackRequest, caller: str = Depends(require_auth)):
    session = store.get_session(session_id, caller)
    if not session:
        raise HTTPException(status_code=404, detail="Session not found or expired")
    if session["steps"] >= MAX_STEPS:
        store.delete_session(session_id, caller)
        return {"session_id": session_id, "status": "failed", "speech_reply": "Too many steps. I stopped the task.",
                "action": "none", "params": {}, "done": True}
    feedback = f"Previous action success: {req.success}"
    if req.error:
        feedback += f". Error: {req.error}"
    if req.screen_summary:
        feedback += f". Screen summary: {req.screen_summary[:1500]}"
    messages = session["messages"] + [{"role": "user", "content": feedback}]
    decision = await ask_ai(messages, validate_decision)
    messages.append({"role": "assistant", "content": json.dumps(decision)})
    store.save_session(session_id, messages, session["steps"] + 1)
    if decision["done"]:
        store.delete_session(session_id, caller)
    return {"session_id": session_id, "status": "completed" if decision["done"] else "in_progress", **decision}


@app.delete("/v1/task/{session_id}")
async def cancel_task(session_id: str, caller: str = Depends(require_auth)):
    return {"cancelled": store.delete_session(session_id, caller)}


@app.post("/v1/plan")
async def plan(req: TaskStartRequest, _caller: str = Depends(require_auth)):
    return await ask_ai(
        [{"role": "system", "content": PLAN_PROMPT},
         {"role": "user", "content": f"Language: {req.language}\nGoal: {req.text}"}],
        validate_plan, max_tokens=900,
    )


@app.post("/v1/command")
async def command(req: TaskStartRequest, _caller: str = Depends(require_auth)):
    decision = await ask_ai(
        [{"role": "system", "content": SYSTEM_PROMPT},
         {"role": "user", "content": f"Language: {req.language}\nRequest: {req.text}"}],
        validate_decision,
    )
    decision["done"] = True
    return decision


def _clean_page(raw: str) -> str:
    raw = re.sub(r"(?is)<(script|style|noscript|svg|nav|footer|header|form).*?>.*?</\1>", " ", raw)
    raw = re.sub(r"(?is)<br\s*/?>|</(p|div|li|h[1-6]|article|section)>", "\n", raw)
    raw = re.sub(r"(?s)<[^>]+>", " ", raw)
    raw = html_lib.unescape(raw)
    raw = re.sub(r"[ \t\r\f\v]+", " ", raw)
    raw = re.sub(r"\n\s*\n+", "\n", raw)
    return raw.strip()[:9000]

def _extract_ddg_results(page: str) -> list:
    results = []
    for match in re.finditer(r'(?is)<a[^>]+class=["\'][^"\']*result__a[^"\']*["\'][^>]+href=["\']([^"\']+)["\'][^>]*>(.*?)</a>', page):
        url = html_lib.unescape(match.group(1))
        title = _clean_page(match.group(2))[:240]
        if url.startswith("//"):
            url = "https:" + url
        parsed = urlparse(url)
        if parsed.scheme == "https" and parsed.hostname and title:
            if not any(x in parsed.hostname.lower() for x in ("duckduckgo.com", "google.com", "bing.com")):
                results.append({"title": title, "url": url})
        if len(results) >= 5:
            break
    return results


@app.post("/v1/research")
async def research(req: ResearchRequest, _caller: str = Depends(require_auth)):
    query = req.query.strip()
    search_url = "https://html.duckduckgo.com/html/?q=" + quote_plus(query)
    pages = []
    try:
        async with httpx.AsyncClient(timeout=httpx.Timeout(12.0), follow_redirects=True,
                                     headers={"User-Agent": "Mozilla/5.0"}) as client:
            search_response = await client.get(search_url)
            search_response.raise_for_status()
            for item in _extract_ddg_results(search_response.text)[:4]:
                if not _safe_https_url(item["url"]):
                    continue
                try:
                    response = await client.get(item["url"])
                    response.raise_for_status()
                    text = _clean_page(response.text)
                    if len(text) > 250:
                        pages.append({"title": item["title"], "url": str(response.url), "content": text[:6500]})
                except httpx.HTTPError:
                    continue
    except httpx.HTTPError as exc:
        log.warning("research search failed: %s", exc)
        raise HTTPException(status_code=502, detail="Web search failed.")
    if not pages:
        raise HTTPException(status_code=502, detail="Could not read any result pages.")
    sources = "\n\n".join(
        f"SOURCE {i + 1}\nTITLE: {p['title']}\nURL: {p['url']}\nCONTENT:\n{p['content']}" for i, p in enumerate(pages)
    )
    result = await ask_ai(
        [{"role": "system", "content": 'You are a web research assistant. Answer using only the supplied sources. '
                                       'Cite as [1], [2]. Return JSON: {"answer": "..."}'},
         {"role": "user", "content": f"Language: {req.language}\nQuestion: {query}\n\nSOURCES:\n{sources}"}],
        validate_answer, max_tokens=900,
    )
    return {"answer": result["answer"], "sources": [{"title": p["title"], "url": p["url"]} for p in pages],
            "pages_read": len(pages)}
