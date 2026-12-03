import json
import os
import uuid
from typing import Literal, Any, Dict, Optional
from datetime import datetime, timedelta

import httpx
from fastapi import FastAPI, HTTPException
from pydantic import BaseModel, Field, ConfigDict

# Groq (optional)
GROQ_API_KEY = os.getenv("GROQ_API_KEY")
GROQ_MODEL = os.getenv("GROQ_MODEL", "llama-3.3-70b-versatile")
GROQ_URL = "https://api.groq.com/openai/v1/chat/completions"

# Gemini (free alternative)
GEMINI_API_KEY = os.getenv("GEMINI_API_KEY")
GEMINI_MODEL = os.getenv("GEMINI_MODEL", "gemini-1.5-flash")
GEMINI_URL = f"https://generativelanguage.googleapis.com/v1beta/models/{GEMINI_MODEL}:generateContent"

app = FastAPI(title="Jarvis AI Command Gateway", version="1.2.0")

sessions: Dict[str, Dict] = {}
SESSION_TTL = timedelta(minutes=15)

SYSTEM_PROMPT = """
You are Jarvis AI, a careful multi-step Android voice assistant.
The user gives a high-level goal. You plan and execute one action at a time.

Allowed actions: launch_app, open_dialer, click_text, type_text, tap_xy, global_action, none.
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
- Prefer launch_app with app_name for most apps (WhatsApp, Gallery, Chrome, YouTube, Settings, etc.).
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

ALLOWED_ACTIONS = {"launch_app", "open_dialer", "click_text", "type_text", "tap_xy", "global_action", "none"}
ALLOWED_GLOBAL = {"HOME", "BACK", "RECENTS", "NOTIFICATIONS", "QUICK_SETTINGS", "POWER_DIALOG"}

def validate_decision(data: Any) -> dict:
    if not isinstance(data, dict):
        raise ValueError("Response must be an object")
    required = {"speech_reply", "action", "params", "done"}
    if not required.issubset(data.keys()):
        raise ValueError("Missing required keys")
    if data["action"] not in ALLOWED_ACTIONS:
        raise ValueError("Unsupported action")
    if not isinstance(data["speech_reply"], str) or len(data["speech_reply"]) > 500:
        raise ValueError("Invalid speech_reply")
    if not isinstance(data["done"], bool):
        raise ValueError("done must be boolean")
    params = data.get("params", {})
    if not isinstance(params, dict):
        raise ValueError("params must be an object")
    if data["action"] == "global_action" and params.get("global_type") not in ALLOWED_GLOBAL:
        raise ValueError("Unsupported global action")
    if data["action"] == "tap_xy":
        x, y = params.get("x"), params.get("y")
        if not isinstance(x, int) or not isinstance(y, int) or not (0 <= x <= 10000 and 0 <= y <= 10000):
            raise ValueError("Invalid coordinates")
    return {
        "speech_reply": data["speech_reply"],
        "action": data["action"],
        "params": params,
        "done": data["done"],
        "reason": data.get("reason", "")
    }

def cleanup_sessions():
    now = datetime.utcnow()
    expired = [sid for sid, s in sessions.items() if now - s["created"] > SESSION_TTL]
    for sid in expired:
        sessions.pop(sid, None)

async def call_gemini(messages: list) -> dict:
    if not GEMINI_API_KEY:
        raise ValueError("GEMINI_API_KEY not set")
    
    # Convert messages to Gemini format
    contents = []
    for msg in messages:
        role = "user" if msg["role"] == "user" else "model"
        contents.append({"role": role, "parts": [{"text": msg["content"]}]})
    
    payload = {
        "contents": contents,
        "generationConfig": {
            "temperature": 0.1,
            "maxOutputTokens": 400,
            "responseMimeType": "application/json"
        }
    }
    
    async with httpx.AsyncClient(timeout=30) as client:
        response = await client.post(
            f"{GEMINI_URL}?key={GEMINI_API_KEY}",
            json=payload
        )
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
        response = await client.post(
            GROQ_URL,
            headers={"Authorization": f"Bearer {GROQ_API_KEY}"},
            json=payload
        )
        response.raise_for_status()
        content = response.json()["choices"][0]["message"]["content"]
        return validate_decision(json.loads(content))

async def call_llm(messages: list) -> dict:
    # Try Gemini first (free), then Groq
    if GEMINI_API_KEY:
        try:
            return await call_gemini(messages)
        except Exception as e:
            print(f"Gemini failed: {e}, trying Groq...")
    if GROQ_API_KEY:
        return await call_groq(messages)
    raise HTTPException(status_code=503, detail="No AI provider configured (set GEMINI_API_KEY or GROQ_API_KEY)")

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
        return {
            "session_id": session_id,
            "status": "in_progress" if not decision["done"] else "completed",
            **decision
        }
    except Exception as e:
        raise HTTPException(status_code=502, detail=f"Failed to start task: {str(e)[:180]}")

@app.post("/v1/task/{session_id}/feedback")
async def task_feedback(session_id: str, req: FeedbackRequest):
    cleanup_sessions()
    session = sessions.get(session_id)
    if not session:
        raise HTTPException(status_code=404, detail="Session not found or expired")
    if session["steps"] >= 8:
        return {
            "session_id": session_id,
            "status": "failed",
            "speech_reply": "Too many steps. Task stopped.",
            "action": "none",
            "params": {},
            "done": True
        }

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
        return {
            "session_id": session_id,
            "status": status,
            **decision
        }
    except Exception as e:
        raise HTTPException(status_code=502, detail=f"Feedback processing failed: {str(e)[:180]}")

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
        raise HTTPException(status_code=502, detail=f"AI response could not be processed: {str(e)[:180]}")
