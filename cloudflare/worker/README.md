# Cloudflare Worker — additive planner route

`plan-handler.js` adds strict `/v1/plan` request handling for the AMRISH VOICE OS planner.

## Integration steps
1. Retrieve and back up the current production Worker source.
2. Preserve its existing `/v1/command`, authentication, CORS, logging and bindings.
3. Import `handlePlanRequest` and route `POST /v1/plan` to it.
4. Apply the same authentication and rate-limiting policy used by `/v1/command` before calling the handler.
5. Ensure `GROQ_API_KEY` and optionally `GROQ_MODEL` are Worker secrets/vars, never source literals.
6. Test invalid payloads, financial domains, oversized plans, provider errors and valid plans on a preview deployment.
7. Promote only after the Android client and local FastAPI contract tests pass.

This file is not deployed. The current live Worker was not fetched or changed in this build session. Do not upload this as a replacement for the live script without merging it with the actual current Worker source. The handler assumes the existing Worker has already authenticated the request; the caller must enforce authentication and rate limits.
