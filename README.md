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

## Multi-step Agent Loop (new)
The backend now supports stateful multi-step tasks:

1. App sends goal to `POST /v1/task`
2. Backend returns first action + `session_id`
3. App executes action, sends feedback (`success`, optional screen summary) to `POST /v1/task/{session_id}/feedback`
4. Backend decides next action
5. Loop continues until `done: true` or max 8 steps

Screen summary (visible text nodes) is sent after each action so the model has basic eyes.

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
│           │   └── AppCatalog.kt
│           └── res/xml/accessibility_service_config.xml
├── backend/
│   ├── app.py
│   └── requirements.txt
├── .github/workflows/build.yml
├── config/.env.example
└── tests/test_action_validation.py