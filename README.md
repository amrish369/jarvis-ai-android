# Jarvis AI — Native Android Control Companion

This repository is a Kotlin Android companion for the AMRISH VOICE OS architecture.

## What is included
- Native Android app (Kotlin, Android SDK 34, min SDK 26)
- Material 3 dark UI with an Arc Reactor-inspired animated voice indicator
- Hindi (`hi-IN`) and English (`en-IN`) SpeechRecognizer modes
- Android TextToSpeech feedback
- Accessibility service for user-authorized UI interaction, gestures and global actions
- Groq JSON action planner behind a small FastAPI gateway (API key stays on the server)
- GitHub Actions workflow to compile a debug APK

## Security and platform boundaries
- Android does **not** permit silent installation, arbitrary privileged control, or guaranteed control of every app.
- The user must explicitly enable Jarvis AI in Android Settings → Accessibility.
- Microphone permission is requested at runtime. Overlay permission is declared but no overlay is drawn by this version.
- Accessibility actions can fail when an app blocks accessibility, uses custom surfaces, is locked, or changes its UI.
- The AI output is schema-validated and actions are restricted to an allowlist. Do not expose the backend publicly without HTTPS, authentication, rate limits and abuse monitoring.
- Do not put `GROQ_API_KEY` in the APK, source control, or `local.properties`.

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
│           │   └── JarvisAction.kt
│           └── res/xml/accessibility_service_config.xml
├── backend/
│   ├── app.py
│   └── requirements.txt
├── .github/workflows/build.yml
├── config/.env.example
└── tests/test_action_validation.py
```

## Build Android app
Requires JDK 17 and Android SDK platform 34.

```bash
cd android
gradle :app:assembleDebug
```

APK output:
`android/app/build/outputs/apk/debug/app-debug.apk`

For a physical phone, configure the backend URL in `android/gradle.properties` or pass:
```bash
gradle :app:assembleDebug -PAPI_BASE_URL=https://YOUR_HTTPS_BACKEND/
```
The URL must end with `/`. For emulator-only local testing, the default is `http://10.0.2.2:8000/`.

## Run the backend
```bash
cd backend
python -m venv .venv
# Windows: .venv\Scripts\activate
source .venv/bin/activate
pip install -r requirements.txt
export GROQ_API_KEY="your-secret-key"
uvicorn app:app --host 0.0.0.0 --port 8000
```
Use HTTPS in production. Configure the Android build with the reachable HTTPS URL. Never commit `.env`.

## First launch
1. Install the APK.
2. Grant microphone permission.
3. Open Android Settings → Accessibility → Downloaded apps/Installed apps → Jarvis AI → enable.
4. Configure and run the backend.
5. Select Hindi or English and tap the reactor to speak.

## Supported actions
- `launch_app`: launches an installed app using a package name or supported common app alias.
- `open_url`: opens a validated HTTPS website in the browser.
- `click_text`: clicks a visible accessibility node by text.
- `type_text`: enters text into the currently focused editable field.
- `tap_xy`: dispatches a tap gesture to screen coordinates.
- `global_action`: HOME, BACK, RECENTS, NOTIFICATIONS, QUICK_SETTINGS, POWER_DIALOG.
- `none`: speech-only response.

The app intentionally does not auto-grant permissions, bypass lock screens, or execute arbitrary shell commands.


## Upgrade included in this source package

This revision adds runtime app discovery and name-based app launching through Android's launcher activities. The AI may return an installed app's visible name (`app_name`) instead of requiring a hard-coded package alias. It also adds an `open_dialer` action using `Intent.ACTION_DIAL`; this only opens the dialer and does not place a call.

### Financial-app restrictions

The Android app filters a conservative set of financial app labels/package-name patterns and known package IDs before app discovery or launch. This is defense in depth, **not a complete global guarantee**: Android does not provide a universal financial-app classification API, package names vary by region/version, and a user can install an app whose identity is not recognizable. Review and extend `AppCatalog.kt` for the exact apps on the target device. No payment, banking, wallet, or UPI workflow is implemented.

### Current limitations (not yet implemented)

- The `Hey` wake-word engine and always-on microphone foreground service are not included in this revision. The existing app still uses the user-initiated Android `SpeechRecognizer` flow.
- Autonomous multi-step planning, persistent task state, and end-to-end task verification are not yet implemented; the backend still returns one action per request.
- Android Accessibility cannot reliably control every screen or app. Secure surfaces, permission prompts, app-specific protections, and OS restrictions may prevent actions.

Do not describe this build as full autonomous phone control until those components are implemented and tested on-device.


## Backend security (v2)
- Every `/v1/*` endpoint needs `Authorization: Bearer <token>`; requests without a valid token get 401. If no token is configured the server refuses everything (503).
- Accepted tokens: the legacy `JARVIS_API_TOKEN`, or a **device token** from `POST /v1/auth/pair` (send `JARVIS_PAIRING_CODE` once). Device tokens are random, stored only as SHA-256 hashes, expire after 30 days, and can be revoked with `POST /v1/auth/revoke`.
- 30 requests/minute per caller; 5 pairing attempts/hour per IP.
- Task sessions and devices are stored in SQLite (`JARVIS_DB_PATH`), so they survive restarts. Idle sessions expire after 15 minutes. Finished sessions are deleted.
- AI routing: `AI_PROVIDER_ORDER` (default `groq,gemini`), a 20 s timeout, one retry on timeouts and 5xx errors, then fallback to the next provider. A failed provider cools down for 60 s. Provider error details are logged on the server and never sent to the client.
- No CORS headers, no `/docs`. Request bodies are never echoed back in errors.

Run locally: `cd backend && pip install -r requirements-dev.txt && pytest -q tests && uvicorn app:app`.

## CI / releases
`.github/workflows/android-apk.yml` runs on every push and PR: backend tests → Android unit tests + lint → debug APK, plus a signed release APK when the signing secrets are set. A stable GitHub Release (used by the in-app updater) is published only from **Actions → Run workflow → release = true**, and only when every job passed.

## v1.3 — offline wake word, screen vision, floating bubble

### Offline "Hey Jarvis"
- Menu → **Start wake listening**. The first time, the app downloads the small Indian-English [Vosk](https://alphacephei.com/vosk/) model (about 37 MB) into app storage. After that the wake word is detected **on the phone, without internet**, using a tiny grammar (`jarvis`, `hey jarvis`), so false wakes and battery use stay low.
- Until the model is downloaded, or if the download fails, the old online Android speech loop is used as a fallback.
- When you say "Jarvis", the wake listener releases the mic and Control X listens for your command **on top of the current app** (through the accessibility service). Listening resumes on its own once the conversation, the agent and its voice are finished.
- The microphone notification stays visible with a Stop button. Settings → **Offline "Hey Jarvis" model** turns the offline engine off.
- Native code ships for `arm64-v8a` and `armeabi-v7a` only, which covers phones. x86 emulators are not supported for the wake word.

### Screen vision for the agent (Android 11+)
- When the accessibility text isn't enough, the agent attaches a small screenshot (720 px JPEG) to `/v1/agent/step`. That happens when the screen has fewer than 8 readable elements, when the last step failed or was a point tap, or when the goal talks about the screen ("screen par kya dikh raha hai", photo, icon, game…).
- The Worker sends it to Gemini 2.5 Flash. The model can then use the new `tap_point {x, y, label}` action, where coordinates are 0–1000 of the screenshot. `tap_point` is accepted only when a screenshot was used. Risky labels (send, pay, delete…) still ask for your OK.
- Control X hides its own overlays during capture. Banking, UPI and trading apps are never captured. Android blacks out secure screens (`FLAG_SECURE`) on its own.
- Settings → **Screen vision for the agent** turns it off. The accessibility config now declares `canTakeScreenshot`, so after updating you may need to toggle Control X off and on in Accessibility.
- **Gateway:** this needs Worker v4 (`cloudflare/worker/worker.js`) deployed, plus `GEMINI_API_KEY` set. Older Workers ignore the screenshot, so the app keeps working text-only.

### Floating Jarvis bubble
- Settings → **Floating Jarvis bubble**. A draggable **J** button floats over every app. It's an accessibility overlay, so it needs no "display over other apps" permission.
- Tap it and speak to send the command to the agent right where you are. Tap it again while the agent runs to stop it. Long-press opens Control X. Drag it to move; it snaps to the nearest edge and remembers its place.

## v1.4 — reliable background conversation, no repeats, self-improvement

### Continuous conversation keeps working in other apps
- Menu → **New voice conversation** now runs in a foreground service (`ConversationService`) with a "Control X conversation" notification. Android only allows background microphone use that way, so listening no longer dies after Control X opens YouTube or another app.
- The loop listens, hands the sentence to the agent, waits until the agent has finished **and stopped talking**, then listens again. Silence restarts quickly; real errors back off.
- Say **"stop" / "bas" / "ruk jao"** to stop a running task. With nothing running, the same words end the conversation. The notification has a Stop button.
- The wake-word listener pauses on its own while a conversation or the bubble is using the mic.

### No more repeated commands
- **"open YouTube" / "YouTube kholo" / "यूट्यूब खोलो"** now opens the app directly on the phone, once, with no AI round trip.
- **Echo filter:** the mic no longer reacts when it picks up Control X's own reply (e.g. "Opening YouTube"). Before, that echo started the same task again.
- **Loop guard:** if the AI asks for the same app, link or search that already worked, the task ends as done. If it repeats the same step three times, or four steps in a row fail, it stops and says so. Worker v5 has the same guard on the server.

### No more trips into Settings / TalkBack
- The screen sent to the AI now always says whether Control X accessibility is ON. Control X's own window is no longer offered as something to tap.
- **Blocked on the phone:** opening Accessibility settings while the service is on, and tapping TalkBack, Select to Speak or screen-reader toggles.
- The accessibility service now declares itself as generic feedback, not spoken feedback, so apps don't treat Control X like a screen reader.
- AI server errors are retried twice before a task fails.

### Self-improvement, day by day (on this phone only)
- Every finished task is saved with what was done and whether it worked. For a similar goal later, the agent gets these results as hints: repeat what worked, avoid what failed. Worker v5 shows the hints to the AI.
- App names that worked are remembered, so "open X" gets faster.
- Say **"galat"** right after a task to mark it as wrong.
- Settings → **What Jarvis has learned** shows the last 7 days' success rate and recent lessons, plus **Forget everything**.
- Deploy **Worker v5** for the server-side hints and repeat guard. The phone-side fixes work with the current Worker too.

## v1.5 — a stronger multi-step agent (ideas from Mobile-Agent-v2, Minitap mobile-use, Panda)

**Why multi-step stopped after 3–4 steps:** two things.
- The live Worker was still v3, so none of the v4/v5 agent improvements were running.
- The agent used Groq `gpt-oss-120b` first. On Groq's free plan that model allows only 8,000 tokens/min and 10 requests/min. One step with a full screen is about 3–4K tokens, so the minute's budget ran out after 2–3 steps.

**What changed (Worker v6 + app):**
- **Model chain:** Gemini first (higher free limits), then Groq `gpt-oss-120b`, then `gpt-oss-20b`. A model that answers "limit reached" (429) is skipped for 60 s. When every model is busy, the Worker answers 503 with `Retry-After`, and the phone waits 10/20/30 s and says "Ek second" instead of failing.
- **Notepad plan memory** (Mobile-Agent-v2 / Panda): every step the AI writes a short plan with `[x]` done / `[ ]` to-do sub-steps, plus facts it found. The phone sends it back next step, so long tasks don't lose track.
- **Reflection:** after every action the phone checks whether the screen actually changed. "Screen UNCHANGED" tells the AI the tap missed, so it tries another way. Taps that change nothing count as misses for the loop guard, and they turn on screenshot vision for the next step.
- **Waits for the screen to load:** instead of fixed delays, the phone waits until two reads 400 ms apart match (max ~5 s). Fast screens go faster, slow apps don't get read half-loaded.
- **Verify before done:** the AI must see proof on screen (message in the chat, toggle on) before it says done. It also closes popups and ads, taps inputs before typing, and waits once when something is loading.
- **Step limit 25** (was 20). Only the last 12 steps go to the AI in full; older ones live in the notepad, which keeps each request small.
- **One-click Worker deploy:** GitHub → Actions → **Deploy Worker** (see `cloudflare/worker/README.md` for the two Cloudflare secrets).
