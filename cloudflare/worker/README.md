# Cloudflare Worker `jarvis-ai-gateway`

`live-worker.snapshot.js` is a **read-only copy** of the Worker the APK talks to now, taken on 2026-12-14
(last deployed 2026-12-02 via API upload). Secrets: `GROQ_API_KEY`, `GEMINI_API_KEY`, `JARVIS_API_TOKEN`
(Worker secrets, not in the code). Nothing in this folder is deployed automatically.

## What the live Worker does
- `GET /health` (public): says which providers are configured.
- `POST /v1/command` and `POST /v1/research`: need `Authorization: Bearer <JARVIS_API_TOKEN>`.
- Groq (`openai/gpt-oss-120b`, 7 s timeout) → Gemini (`gemini-2.5-flash`) fallback. Strict action validation, plus financial-host blocking on URLs.

## Gaps found (not changed yet)
1. No `/v1/plan` or `/v1/task` routes, so the app's planner gets a 404 from the live gateway.
2. One static token for every device and no pairing. The same token sits inside the APK.
3. No rate limiting.
4. `Access-Control-Allow-Origin: *`, which isn't needed because the app is not a browser.
5. The Gemini key is sent in the URL query string.
6. The token is compared with `!==`, which is not constant-time.
7. No `compatibility_date` is set.

`plan-handler.js` is a draft `/v1/plan` route to merge into this source. Change the live Worker only from this
snapshot, test it on a preview deployment first, and get the owner's approval.
