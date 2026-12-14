# Jarvis AI — Native Android Control Companion

This repository is a Kotlin Android companion for the AMRISH VOICE OS architecture.

## What is included
- Native Android app (Kotlin, Android SDK 34, min SDK 26)
- Material 3 dark UI with an Arc Reactor-inspired animated voice indicator
- Hindi (`hi-IN`) and English (`en-IN`) SpeechRecognizer modes
- Android TextToSpeech feedback
- Accessibility service for user-authorized UI interaction, gestures and global actions
- Groq JSON action planner behind a small FastAPI gateway (API key stays on the server)
- **Multi-step agent loop** (plan → execute → feedback → next action)
- GitHub Actions workflow to compile a debug APK

## Security and platform boundaries
- Android does **not** permit silent installation, arbitrary privileged control, or guaranteed control of every app.
- The user must explicitly enable Jarvis AI in Android Settings → Accessibility.
- Microphone permission is requested at runtime. Overlay permission is declared but no overlay is drawn by this version.
- Accessibility actions can fail when an app blocks accessibility, uses custom surfaces, is locked, or changes its UI.
- The AI output is schema-validated and actions are restricted to an allowlist. Do not expose the backend publicly without HTTPS, authentication, rate limits and abuse monitoring.
- Do not put `GROQ_API_KEY` in the APK, source control, or `local.properties`.

## Multi-step phone agent (v1.2)
The live server is the Cloudflare Worker in `worker/worker.js` (deployed as `jarvis-ai-gateway`).
`backend/app.py` is the older FastAPI prototype and is not used by the app.

1. You speak a goal ("YouTube par lofi chalao", "Rahul ko WhatsApp par hi bhejo").
2. The app sends the goal, the steps done so far and the current screen (numbered elements) to `POST /v1/agent/step`.
3. The worker returns ONE next action; the app runs it, waits for the screen to load, reads it again and repeats.
4. Stops when the goal is done, you press STOP (in the app or the floating button over other apps), or after 20 steps.

Actions: launch_app, open_url, web_search, youtube, maps, research_web, set_alarm, set_timer, open_dialer, call,
compose_sms, whatsapp, click (by element number), click_text, long_press, type_text, scroll, global_action, wait,
torch, volume, media, open_settings, none.

Safety: anything that sends, calls, pays, buys, deletes, posts or books shows an **Allow / Cancel** box on screen first
(checked on the server and again on the phone). Banking/UPI/wallet/trading apps and finance sites stay blocked.

Worker tests: `node worker/worker.test.mjs` (also run in GitHub Actions).

## Project structure
```text
AMRISH_VOICE_OS/
├── android/
│   ├── settings.gradle
│   ├── build.gradle
│   └── app/
│       ├── build.gradle
│       └── src/main/
│           ├── AndroidManifest.xml
│           ├── java/com/amrish/jarvis/
│           │   ├── MainActivity.kt
│           │   ├── JarvisAccessibilityService.kt
│           │   ├── JarvisApi.kt
│           │   ├── JarvisAction.kt
│           │   ├── AgentRunner.kt
│           │   ├── ActionExecutor.kt
│           │   ├── ContactResolver.kt
│           │   └── AppCatalog.kt
│           └── res/xml/accessibility_service_config.xml
├── worker/                  # live Cloudflare Worker (jarvis-ai-gateway)
│   ├── worker.js
│   └── worker.test.mjs
├── backend/                 # legacy FastAPI prototype
│   ├── app.py
│   └── requirements.txt
├── .github/workflows/build.yml
├── config/.env.example
└── tests/test_action_validation.py
