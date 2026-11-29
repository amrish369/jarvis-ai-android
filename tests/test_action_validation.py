import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "backend"))
from app import validate_decision

def test_none_action():
    assert validate_decision({
        "speech_reply": "Namaste",
        "action": "none",
        "params": {}
    })["action"] == "none"

def test_reject_unknown_action():
    try:
        validate_decision({"speech_reply": "x", "action": "shell", "params": {}})
        assert False
    except ValueError:
        assert True

def test_reject_invalid_global():
    try:
        validate_decision({
            "speech_reply": "x",
            "action": "global_action",
            "params": {"global_type": "FORMAT_DEVICE"}
        })
        assert False
    except ValueError:
        assert True
