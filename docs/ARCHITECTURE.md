# AMRISH VOICE OS — Target Architecture

Status: architecture baseline and local Phase-1 groundwork. Planned components are not claimed to be implemented.

## Preserve
- Android application ID and package: `com.amrish.jarvis`
- Existing Kotlin voice UI, SpeechRecognizer, TextToSpeech, Accessibility service, AppCatalog, JarvisAction and OkHttp client
- Existing FastAPI/Groq development gateway
- Existing Cloudflare Worker as intended production gateway (live source still needs audit)
- GitHub Actions build workflow and current tests

Refactor incrementally. Do not remove existing features until replacements compile, tests pass and device checks succeed.

## Target layers
1. Voice: user-visible listening, optional wake word, foreground service, Hindi/English speech, TTS, interruption and stop.
2. Intelligence: intent routing, context assembly, provider abstraction, response generation and approved-memory retrieval.
3. Task engine: durable plan/state, dependencies, executor, bounded retries, cancellation and independent verification.
4. Android control: app discovery, semantic accessibility observation, node resolution, gestures, foreground-app verification.
5. Browser: browser discovery, navigation, page observation, semantic interaction, domain policy and verification.
6. Memory: local Room records, Keystore-protected keys, retention controls and opt-in encrypted cloud sync.
7. Safety: local enforcement before every action, financial app/domain deny policy, approvals and fail-closed unknown sensitive targets.
8. Gateway: Cloudflare Worker production gateway; FastAPI local adapter; shared versioned contract.
9. Diagnostics: redacted logs, correlation IDs, bounded retention and visible task states.

## Execution flow
Voice/Text -> Intent Router -> Context + Planner -> Typed Task Plan -> Local Safety Policy -> Approval Gate -> Executor -> Android/Browser Agent -> Observer -> Verifier -> Task/Memory Result -> Voice Response.

AI proposes structured actions; it does not execute arbitrary shell commands or bypass local policy.

## Safety
- Deny financial apps and financial domains at discovery, launch, planning, navigation and execution layers.
- Unknown/ambiguous apps or domains are not automated until reviewed and classified safe.
- No banking, UPI, wallet, trading or investment workflows; no arbitrary shell, silent permissions, lock-screen/CAPTCHA bypass.
- Messages, purchases, deletion and submissions require explicit confirmation or remain disabled.
- Microphone activity must be visible and user-controllable.
- Never store passwords, API keys, OTPs or payment credentials as conversational memory.
- Local restrictions remain effective offline.
- Android has no universal financial-app classifier. Maintain a versioned package/domain registry and fail closed on ambiguity.

## API security
- Cloudflare Worker is intended production gateway; inspect its live source before changing it.
- Groq credential belongs only in Cloudflare secret bindings.
- Remove permanent `API_TOKEN` embedding in Android `BuildConfig`; APK strings are extractable.
- Use device enrollment and short-lived revocable tokens, HTTPS, strict schemas, request limits, rate limits, abuse monitoring and redacted logs.
- FastAPI local adapter must implement identical versioned request/response schemas and validation.

## Rollout
- Preserve applicationId, signing continuity and current commands.
- Keep package `com.amrish.jarvis` while moving responsibilities gradually.
- Use feature flags for risky features.
- Work on an upgrade branch and PR; never force-push or silently replace `main`.
- Every phase needs automated tests, debug APK, physical-device validation and written acceptance results.

## Non-goals
No universal Android control, stealth microphone capture, security bypass, financial-app automation or guaranteed access to arbitrary websites.
