import json
import os
import uuid
import re
import html as html_lib
from typing import Literal, Any, Dict, Optional
from datetime import datetime, timedelta
from urllib.parse import quote_plus, urlparse

import httpx
from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field, ConfigDict

GROQ_API_KEY = os.getenv("GROQ_API_KEY")
GROQ_MODEL = os.getenv("GROQ_MODEL", "llama-3.3-70b-versatile")
GROQ_URL = "https://api.groq.com/openai/v1/chat/completions"

GEMINI_API_KEY = os.getenv("GEMINI_API_KEY")
GEMINI_MODEL = os.getenv("GEMINI_MODEL", "gemini-1.5-flash")
GEMINI_URL = f"https://generativelanguage.googleapis.com/v1beta/models/{GEMINI_MODEL}:generateContent"

app = FastAPI(title="Jarvis AI Command Gateway", version="1.3.0")

sessions: Dict[str, Dict] = {}
SESSION_TTL = timedelta(minutes=15)

SYSTEM_PROMPT = """
You are Jarvis AI, a careful multi-step Android voice assistant.
The user gives a high-level goal. You plan and execute one action at a time.

Allowed actions: launch_app, open_dialer, click_text, type_text, tap_xy, global_action, open_url, none.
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

class TaskStartRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    text: str = Field(min_length=1, max_length=1500)
    language: Literal["hi-IN", "en-IN"] = "hi-IN"

class FeedbackRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    success: bool
    error: Optional[str] = None
    screen_summary: Optional[str] = Field(None, max_length=2000)

class ResearchRequest(BaseModel):
    model_config = ConfigDict(extra="forbid")
    query: str = Field(min_length=2, max_length=1000)
    language: Literal["hi-IN", "en-IN"] = "hi-IN"
    history: list[dict[str, str]] = Field(default_factory=list, max_length=8)

ALLOWED_ACTIONS = {"launch_app", "open_dialer", "click_text", "type_text", "tap_xy", "global_action", "open_url", "none"}
ALLOWED_GLOBAL = {"HOME", "BACK", "RECENTS", "NOTIFICATIONS", "QUICK_SETTINGS", "POWER_DIALOG"}

def _safe_https_url(raw: Any) -> bool:
    if not isinstance(raw, str):
        return False
    try:
        parsed = urlparse(raw)
        host = (parsed.hostname or "").lower().rstrip(".")
        blocked = ("bank", "banking", "upi", "phonepe", "paytm", "gpay", "wallet", "trading", "broker", "investment", "demat", "stock")
        return (
            parsed.scheme == "https"
            and bool(host)
            and not any(x in host for x in blocked)
            and parsed.username is None
            and parsed.password is None
        )
    except Exception:
        return False

def validate_decision(data: Any) -> dict:
    if not isinstance(data, dict):
        raise ValueError("Response must be an object")
    required = {"speech_reply", "action", "params"}
    if not required.issubset(set(data.keys())):
        raise ValueError("Missing required keys")
    if set(data.keys()) - required - {"done", "reason", "session_id", "status"}:
        raise ValueError("Unexpected response keys")
    if data["action"] not in ALLOWED_ACTIONS:
        raise ValueError("Unsupported action")
    if not isinstance(data["speech_reply"], str) or len(data["speech_reply"]) > 500:
        raise ValueError("Invalid speech_reply")
    params = data.get("params", {})
    if not isinstance(params, dict):
        raise ValueError("params must be an object")
    if data["action"] == "global_action" and params.get("global_type") not in ALLOWED_GLOBAL:
        raise ValueError("Unsupported global action")
    if data["action"] == "tap_xy":
        x, y = params.get("x"), params.get("y")
        if not isinstance(x, int) or not isinstance(y, int) or not (0 <= x <= 10000 and 0 <= y <= 10000):
            raise ValueError("Invalid coordinates")
    if data["action"] == "open_url" and not _safe_https_url(params.get("url")):
        raise ValueError("Unsafe URL")
    if data["action"] == "launch_app" and not (params.get("app_name", "").strip() or params.get("package", "").strip()):
        raise ValueError("App target is required")
    if data["action"] == "click_text" and not params.get("target_text", "").strip():
        raise ValueError("Target text is required")
    return {
        "speech_reply": data["speech_reply"],
        "action": data["action"],
        "params": params,
        "done": data.get("done", True),
        "reason": data.get("reason", "")
    }

def validate_plan(data: Any) -> dict:
    if not isinstance(data, dict) or "speech_reply" not in data or "plan" not in data:
        raise ValueError("Invalid plan envelope")
    speech = data["speech_reply"]
    steps = data["plan"]
    if not isinstance(speech, str) or len(speech) > 500:
        raise ValueError("Invalid speech_reply")
    if not isinstance(steps, list) or not 1 <= len(steps) <= 8:
        raise ValueError("Plan must contain 1 to 8 steps")
    validated = []
    for step in steps:
        if not isinstance(step, dict):
            raise ValueError("Invalid plan step")
        action = step.get("action")
        params = step.get("params", {})
        confirm = step.get("requires_confirmation", False)
        if action not in ALLOWED_ACTIONS:
            raise ValueError("Unsupported plan action")
        if action in {"click_text", "type_text", "tap_xy"} and not confirm:
            raise ValueError("This action requires confirmation")
        validate_decision({"speech_reply": speech, "action": action, "params": params})
        validated.append({"action": action, "params": params, "requires_confirmation": confirm})
    return {"speech_reply": speech, "plan": validated}

def cleanup_sessions():
    now = datetime.utcnow()
    expired = [sid for sid, s in sessions.items() if now - s["created"] > SESSION_TTL]
    for sid in expired:
        sessions.pop(sid, None)

async def call_gemini(messages: list) -> dict:
    if not GEMINI_API_KEY:
        raise ValueError("GEMINI_API_KEY not set")
    contents = []
    for msg in messages:
        role = "user" if msg["role"] == "user" else "model"
        contents.append({"role": role, "parts": [{"text": msg["content"]}]})
    payload = {
        "contents": contents,
        "generationConfig": {"temperature": 0.1, "maxOutputTokens": 400, "responseMimeType": "application/json"}
    }
    async with httpx.AsyncClient(timeout=30) as client:
        response = await client.post(f"{GEMINI_URL}?key={GEMINI_API_KEY}", json=payload)
        response.raise_for_status()
        data = response.json()
        text = data["candidates"][0]["content"]["parts"][0]["text"]
        return validate_decision(json.loads(text))

async def call_groq(messages: list) -> dict:
    if not GROQ_API_KEY:
        raise ValueError("GROQ_API_KEY not set")
    payload = {
        "model": GROQ_MODEL,
        "temperature": 0.1,
        "max_tokens": 400,
        "response_format": {"type": "json_object"},
        "messages": messages
    }
    async with httpx.AsyncClient(timeout=30) as client:
        response = await client.post(GROQ_URL, headers={"Authorization": f"Bearer {GROQ_API_KEY}"}, json=payload)
        response.raise_for_status()
        content = response.json()["choices"][0]["message"]["content"]
        return validate_decision(json.loads(content))

async def call_llm(messages: list) -> dict:
    if GEMINI_API_KEY:
        try:
            return await call_gemini(messages)
        except Exception:
            pass
    if GROQ_API_KEY:
        return await call_groq(messages)
    raise HTTPException(status_code=503, detail="No AI provider configured")

@app.get("/health")
async def health():
    cleanup_sessions()
    provider = "gemini" if GEMINI_API_KEY else ("groq" if GROQ_API_KEY else "none")
    return {"status": "ok", "provider": provider, "active_sessions": len(sessions)}

@app.post("/v1/task")
async def start_task(req: TaskStartRequest):
    cleanup_sessions()
    session_id = str(uuid.uuid4())
    messages = [
        {"role": "system", "content": SYSTEM_PROMPT},
        {"role": "user", "content": f"Language: {req.language}\nGoal: {req.text}"}
    ]
    try:
        decision = await call_llm(messages)
        sessions[session_id] = {
            "messages": messages + [{"role": "assistant", "content": json.dumps(decision)}],
            "created": datetime.utcnow(),
            "steps": 1,
            "goal": req.text,
            "language": req.language
        }
        return {"session_id": session_id, "status": "in_progress" if not decision["done"] else "completed", **decision}
    except Exception as e:
        raise HTTPException(status_code=502, detail=f"Failed to start task: {str(e)[:180]}")

@app.post("/v1/task/{session_id}/feedback")
async def task_feedback(session_id: str, req: FeedbackRequest):
    cleanup_sessions()
    session = sessions.get(session_id)
    if not session:
        raise HTTPException(status_code=404, detail="Session not found or expired")
    if session["steps"] >= 8:
        return {"session_id": session_id, "status": "failed", "speech_reply": "Too many steps.", "action": "none", "params": {}, "done": True}
    feedback_text = f"Previous action success: {req.success}"
    if req.error:
        feedback_text += f". Error: {req.error}"
    if req.screen_summary:
        feedback_text += f". Screen summary: {req.screen_summary[:800]}"
    session["messages"].append({"role": "user", "content": feedback_text})
    session["steps"] += 1
    try:
        decision = await call_llm(session["messages"])
        session["messages"].append({"role": "assistant", "content": json.dumps(decision)})
        status = "completed" if decision["done"] else "in_progress"
        return {"session_id": session_id, "status": status, **decision}
    except Exception as e:
        raise HTTPException(status_code=502, detail=f"Feedback failed: {str(e)[:180]}")

@app.post("/v1/command")
async def command(req: TaskStartRequest):
    try:
        decision = await call_llm([
            {"role": "system", "content": SYSTEM_PROMPT},
            {"role": "user", "content": f"Language: {req.language}\nRequest: {req.text}"}
        ])
        decision["done"] = True
        return decision
    except Exception as e:
        raise HTTPException(status_code=502, detail=f"AI error: {str(e)[:180]}")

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
async def research(req: ResearchRequest):
    if not (GROQ_API_KEY or GEMINI_API_KEY):
        raise HTTPException(status_code=503, detail="AI gateway is not configured")
    query = req.query.strip()
    search_url = "https://html.duckduckgo.com/html/?q=" + quote_plus(query)
    try:
        async with httpx.AsyncClient(timeout=httpx.Timeout(12.0), follow_redirects=True, headers={"User-Agent": "Mozilla/5.0"}) as client:
            search_response = await client.get(search_url)
            search_response.raise_for_status()
            results = _extract_ddg_results(search_response.text)
            if not results:
                raise HTTPException(status_code=502, detail="No search results")
            pages = []
            for item in results[:4]:
                try:
                    parsed = urlparse(item["url"])
                    if parsed.scheme != "https" or not parsed.hostname:
                        continue
                    host = parsed.hostname.lower()
                    if any(x in host for x in ("bank", "upi", "phonepe", "paytm", "trading")):
                        continue
                    response = await client.get(item["url"])
                    response.raise_for_status()
                    text = _clean_page(response.text)
                    if len(text) > 250:
                        pages.append({"title": item["title"], "url": str(response.url), "content": text[:6500]})
                except Exception:
                    continue
    except HTTPException:
        raise
    except Exception as exc:
        raise HTTPException(status_code=502, detail=f"Search failed: {str(exc)[:160]}")
    if not pages:
        raise HTTPException(status_code=502, detail="Could not read pages")
    source_block = "\n\n".join(f"SOURCE {i+1}\nTITLE: {p['title']}\nURL: {p['url']}\nCONTENT:\n{p['content']}" for i, p in enumerate(pages))
    messages = [
        {"role": "system", "content": "You are a web research assistant. Answer using only the supplied sources. Cite as [1], [2]."},
        {"role": "user", "content": f"Language: {req.language}\nQuestion: {query}\n\nSOURCES:\n{source_block}"}
    ]
    try:
        decision = await call_llm(messages)
        return {
            "answer": decision.get("speech_reply", "Research complete")[:7000],
            "sources": [{"title": p["title"], "url": p["url"]} for p in pages],
            "pages_read": len(pages)
        }
    except Exception as e:
        raise HTTPException(status_code=502, detail=f"Research failed: {str(e)[:160]}")
