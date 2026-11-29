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
- `click_text`: clicks a visible accessibility node by text.
- `type_text`: enters text into the currently focused editable field.
- `tap_xy`: dispatches a tap gesture to screen coordinates.
- `global_action`: HOME, BACK, RECENTS, NOTIFICATIONS, QUICK_SETTINGS, POWER_DIALOG.
- `none`: speech-only response.

The app intentionally does not auto-grant permissions, bypass lock screens, or execute arbitrary shell commands.
