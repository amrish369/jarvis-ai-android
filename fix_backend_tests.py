from pathlib import Path
import shutil
from datetime import datetime
import re

p = Path("backend/app.py")
s = p.read_text()

backup = Path.home() / ("app-py-backup-" + datetime.now().strftime("%Y%m%d-%H%M%S"))
backup.mkdir(parents=True)
shutil.copy2(p, backup / "app.py")

if "def validate_plan(" in s:
    raise SystemExit("validate_plan already exists. Stopping safely.")

start = s.index("def validate_decision(data: Any) -> dict:")
end = s.index("\n@app.get(\"/health\")", start)

replacement = r'''
def _safe_https_url(raw: Any) -> bool:
    from urllib.parse import urlparse
    if not isinstance(raw, str):
        return False
    try:
        parsed = urlparse(raw)
        host = (parsed.hostname or "").lower().rstrip(".")
        blocked = (
            "bank", "banking", "upi", "phonepe", "paytm",
            "gpay", "wallet", "trading", "broker", "investment",
            "demat", "stock"
        )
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
    if set(data) != {"speech_reply", "action", "params"}:
        raise ValueError("Unexpected response keys")

    action = data["action"]
    if action not in ALLOWED_ACTIONS:
        raise ValueError("Unsupported action")

    speech = data["speech_reply"]
    params = data["params"]
    if not isinstance(speech, str) or len(speech) > 500:
        raise ValueError("Invalid speech_reply")
    if not isinstance(params, dict):
        raise ValueError("params must be an object")

    allowed_params = {
        "launch_app": {"package", "app_name"},
        "open_dialer": {"phone_number"},
        "call_contact": {"contact_name"},
        "click_text": {"target_text"},
        "type_text": {"input_text"},
        "tap_xy": {"x", "y"},
        "global_action": {"global_type"},
        "open_url": {"url"},
        "none": set(),
    }
    if set(params) - allowed_params.get(action, set()):
        raise ValueError("Unexpected action parameter")

    for key, value in params.items():
        if not isinstance(value, str) or len(value) > 4000:
            if key not in {"x", "y"}:
                raise ValueError("Invalid parameter")

    if action == "launch_app":
        if not (params.get("app_name", "").strip() or params.get("package", "").strip()):
            raise ValueError("App target is required")
    elif action == "call_contact":
        if not params.get("contact_name", "").strip():
            raise ValueError("Contact name is required")
    elif action == "click_text":
        if not params.get("target_text", "").strip():
            raise ValueError("Target text is required")
    elif action == "type_text":
        if not isinstance(params.get("input_text"), str) or not params["input_text"].strip():
            raise ValueError("Input text is required")
    elif action == "open_dialer":
        if "phone_number" in params and not params["phone_number"].strip():
            raise ValueError("Invalid phone number")
    elif action == "global_action":
        if params.get("global_type") not in ALLOWED_GLOBAL:
            raise ValueError("Unsupported global action")
    elif action == "tap_xy":
        x, y = params.get("x"), params.get("y")
        if type(x) is not int or type(y) is not int:
            raise ValueError("Coordinates must be integers")
        if not (0 <= x <= 10000 and 0 <= y <= 10000):
            raise ValueError("Invalid coordinates")
    elif action == "open_url":
        if not _safe_https_url(params.get("url")):
            raise ValueError("Unsafe URL")

    return {"speech_reply": speech, "action": action, "params": params}


PLAN_ACTIONS = {
    "launch_app", "open_dialer", "call_contact", "click_text",
    "type_text", "tap_xy", "global_action", "open_url", "none"
}


def validate_plan(data: Any) -> dict:
    if not isinstance(data, dict) or set(data) != {"speech_reply", "plan"}:
        raise ValueError("Invalid plan envelope")

    speech = data["speech_reply"]
    steps = data["plan"]
    if not isinstance(speech, str) or len(speech) > 500:
        raise ValueError("Invalid speech_reply")
    if not isinstance(steps, list) or not 1 <= len(steps) <= 8:
        raise ValueError("Plan must contain 1 to 8 steps")

    validated = []
    for step in steps:
        if not isinstance(step, dict) or set(step) != {
            "action", "params", "requires_confirmation"
        }:
            raise ValueError("Invalid plan step")

        action = step["action"]
        params = step["params"]
        confirm = step["requires_confirmation"]

        if action not in PLAN_ACTIONS:
            raise ValueError("Unsupported plan action")
        if not isinstance(params, dict) or type(confirm) is not bool:
            raise ValueError("Invalid plan step fields")

        if action in {"click_text", "type_text", "tap_xy"} and not confirm:
            raise ValueError("This action requires confirmation")

        # Reuse the strict action validator for parameter and URL checks.
        validate_decision({
            "speech_reply": speech,
            "action": action,
            "params": params
        })

        validated.append({
            "action": action,
            "params": params,
            "requires_confirmation": confirm
        })

    return {"speech_reply": speech, "plan": validated}
'''

s = s[:start] + replacement + s[end:]
p.write_text(s)
print("Backend validators updated.")
print("Backup:", backup)
