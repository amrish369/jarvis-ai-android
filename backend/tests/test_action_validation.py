import pytest

from app import validate_decision


def envelope(action, params=None):
    return {"speech_reply": "Done", "action": action, "params": params or {}}


def test_none_action():
    assert validate_decision(envelope("none"))["action"] == "none"


def test_launch_app_accepts_app_name():
    assert validate_decision(envelope("launch_app", {"app_name": "Instagram"}))["params"]["app_name"] == "Instagram"


def test_launch_app_requires_target():
    with pytest.raises(ValueError):
        validate_decision(envelope("launch_app"))


def test_open_dialer_is_allowed():
    assert validate_decision(envelope("open_dialer", {"phone_number": "1234567890"}))["action"] == "open_dialer"


def test_unknown_action_rejected():
    with pytest.raises(ValueError):
        validate_decision(envelope("shell", {"command": "whoami"}))


def test_unknown_top_level_key_rejected():
    data = envelope("none") | {"debug": True}
    with pytest.raises(ValueError):
        validate_decision(data)


def test_unknown_action_parameter_rejected():
    with pytest.raises(ValueError):
        validate_decision(envelope("none", {"shell": "id"}))


def test_click_text_requires_nonempty_target():
    with pytest.raises(ValueError):
        validate_decision(envelope("click_text", {"target_text": "  "}))


def test_type_text_requires_string():
    with pytest.raises(ValueError):
        validate_decision(envelope("type_text", {"input_text": 123}))


def test_global_action_allowlist():
    assert validate_decision(envelope("global_action", {"global_type": "BACK"}))
    with pytest.raises(ValueError):
        validate_decision(envelope("global_action", {"global_type": "FORMAT_DEVICE"}))


def test_coordinates_require_exact_integers():
    with pytest.raises(ValueError):
        validate_decision(envelope("tap_xy", {"x": True, "y": 10}))
    with pytest.raises(ValueError):
        validate_decision(envelope("tap_xy", {"x": -1, "y": 10}))


def test_dialer_number_type_is_checked():
    with pytest.raises(ValueError):
        validate_decision(envelope("open_dialer", {"phone_number": 1234567890}))


def test_open_url_requires_https_and_nonfinancial_host():
    with pytest.raises(ValueError):
        validate_decision(envelope("open_url", {"url": "http://example.org"}))
    with pytest.raises(ValueError):
        validate_decision(envelope("open_url", {"url": "https://mybank.example"}))
    assert validate_decision(envelope("open_url", {"url": "https://example.org"}))["action"] == "open_url"
