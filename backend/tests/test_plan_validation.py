import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from app import validate_plan
import pytest

def test_valid_two_step_plan():
    plan = validate_plan({
        "speech_reply": "Opening browser and searching",
        "plan": [
            {"action": "launch_app", "params": {"app_name": "Chrome"}, "requires_confirmation": False},
            {"action": "click_text", "params": {"target_text": "Search"}, "requires_confirmation": True},
        ],
    })
    assert len(plan["plan"]) == 2

def test_rejects_unconfirmed_text_entry():
    with pytest.raises(ValueError):
        validate_plan({
            "speech_reply": "Doing it",
            "plan": [{"action": "type_text", "params": {"input_text": "hello"}, "requires_confirmation": False}],
        })

def test_rejects_shell_action():
    with pytest.raises(ValueError):
        validate_plan({
            "speech_reply": "Doing it",
            "plan": [{"action": "shell", "params": {}, "requires_confirmation": True}],
        })

def test_rejects_more_than_eight_steps():
    steps = [{"action": "none", "params": {}, "requires_confirmation": False}] * 9
    with pytest.raises(ValueError):
        validate_plan({"speech_reply": "x", "plan": steps})


def test_financial_url_is_rejected():
    with pytest.raises(ValueError):
        validate_plan({
            "speech_reply": "Opening",
            "plan": [{
                "action": "open_url",
                "params": {"url": "https://mybank.example"},
                "requires_confirmation": False
            }]
        })

def test_https_url_step_is_allowed():
    plan = validate_plan({
        "speech_reply": "Opening site",
        "plan": [{
            "action": "open_url",
            "params": {"url": "https://example.org"},
            "requires_confirmation": False
        }]
    })
    assert plan["plan"][0]["action"] == "open_url"
