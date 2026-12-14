# Cloudflare Worker `jarvis-ai-gateway`

- `worker.js`: v2 source, the gateway the APK talks to. `/v1/plan` is merged in here.
- `live-worker.snapshot.js`: read-only copy of v1, the version live until v2 goes live (Cloudflare version `1b4e1fdf`, deployed 2026-12-02). Use it as the rollback reference.
- Tests: `node --test cloudflare/worker/test/worker.test.mjs`. CI runs these on every push.
- Live smoke test: put a URL in `smoke-target.txt` and push. The **Gateway smoke test** workflow then calls each route with the real `JARVIS_API_TOKEN` secret and prints only status codes.

## Routes
| Route | Auth | Notes |
| --- | --- | --- |
| `GET /health` | public | `version`, providers configured, `pairing_enabled` |
| `POST /v1/command` | Bearer | unchanged from v1 |
| `POST /v1/research` | Bearer | unchanged from v1 |
| `POST /v1/plan` | Bearer | 1–8 validated steps; click/type/tap need confirmation; finance apps/hosts refused |
| `POST /v1/auth/pair` | pairing code | returns a 30-day signed device token (`dv1.…`) |

## Auth
- Legacy `JARVIS_API_TOKEN` keeps working, so existing APKs don't break. It's compared in constant time.
- Device pairing turns on only when both `JARVIS_PAIRING_CODE` (8+ characters) and `JARVIS_SIGNING_KEY` Worker secrets are set. Device tokens are HMAC-signed and expire after 30 days. To revoke every device token, rotate `JARVIS_SIGNING_KEY`. There's no per-device revoke because the Worker has no storage.
- Pairing allows 5 attempts per hour per IP. Bad tokens are limited to 20 per minute per IP.

## Rate limit
30 requests/minute per caller. Uses the `LIMITER` Workers Rate Limiting binding, and falls back to a per-isolate counter.

## Deploying
1. Upload a version without deploying it.
2. Test the version's preview URL (`<id8>-jarvis-ai-gateway.yadavamarish11.workers.dev`) with the smoke test.
3. Deploy 100% only after the owner approves.

Rollback: deploy version `1b4e1fdf-6bf9-4c57-b3ae-3933b3797417` again.
