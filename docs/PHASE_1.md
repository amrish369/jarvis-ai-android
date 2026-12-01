# Phase 1 — Gateway action-contract hardening

This patch strengthens the existing FastAPI development adapter without changing Android behaviour or the deployed Cloudflare Worker.

## Contract
`POST /v1/command` accepts only `{text, language}`. A successful response is exactly `{speech_reply, action, params}`. Every action has an explicit parameter schema. Unknown keys, wrong types, missing fields, invalid coordinates and oversized values are rejected.

Allowed actions remain backward-compatible: `launch_app`, `open_dialer`, `click_text`, `type_text`, `tap_xy`, `global_action`, `none`.

## Safety boundary
The planner prompt is not a security boundary. The Android app must still enforce the local policy before dispatch. This patch validates syntax and action shape only; it does not claim comprehensive financial-app classification or secure device authentication.

## Apply
Copy `backend/app.py` and `backend/tests/test_action_validation.py` into the matching paths in the repository, preserving any local uncommitted changes. Run:

```bash
cd backend
python -m pip install -r requirements.txt pytest
python -m pytest -q
```

Then run the existing debug APK build and physical-device regression tests. Do not deploy the Worker until its current implementation and contract have been inspected.
