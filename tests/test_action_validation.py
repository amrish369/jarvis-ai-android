import sys
from pathlib import Path
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "backend"))
from app import validate_decision


def test_none_action():
    assert validate_decision({"speech_reply": "Namaste", "action": "none", "params": {}})["action"] == "none"


def test_reject_unknown_action():
    try:
        validate_decision({"speech_reply": "x", "action": "shell", "params": {}})
        assert False
    except ValueError:
        assert True


def test_reject_invalid_global():
    try:
        validate_decision({"speech_reply": "x", "action": "global_action", "params": {"global_type": "FORMAT_DEVICE"}})
        assert False
    except ValueError:
        assert True


def test_open_dialer_action_is_allowed():
    result = validate_decision({"speech_reply": "Dialer khol raha hoon", "action": "open_dialer", "params": {"phone_number": "1234567890"}})
    assert result["action"] == "open_dialer"


def test_reject_unknown_dialer_parameter_type():
    try:
        validate_decision({"speech_reply": "x", "action": "open_dialer", "params": {"phone_number": 12345}})
        assert False
    except ValueError:
        assert True


def test_allow_explicit_https_browser_url():
    assert validate_decision({"speech_reply": "Opening", "action": "open_url", "params": {"url": "https://example.com"}})["action"] == "open_url"


def test_reject_non_web_browser_schemes():
    try:
        validate_decision({"speech_reply": "x", "action": "open_url", "params": {"url": "javascript:alert(1)"}})
        assert False
    except ValueError:
        assert True


def test_reject_url_with_credentials():
    try:
        validate_decision({"speech_reply": "x", "action": "open_url", "params": {"url": "https://user:pass@example.com"}})
        assert False
    except ValueError:
        assert True


def test_allow_web_search():
    assert validate_decision({"speech_reply": "Searching", "action": "web_search", "params": {"query": "weather in Delhi"}})["action"] == "web_search"
