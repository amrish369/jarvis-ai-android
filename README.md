# Jarvis AI — Native Android Control Companion

Jarvis is a user-initiated Android voice companion. It is not a background agent and cannot silently install updates or reliably control every app/page.

## Features
- Hindi (`hi-IN`) and English (`en-IN`) push-to-talk voice commands and speech feedback.
- User-enabled Android Accessibility actions for visible UI text, focused text fields, taps, and system navigation.
- Basic browser intents: open an explicitly requested HTTP(S) URL, search the web, go back, and attempt visible Forward/Refresh controls.
- Startup/manual check for a newer published GitHub Release. The app opens the release page; Android/user confirmation is required to install an APK.
- AI command gateway keeps the Groq API key on the server and validates a restricted action allowlist.

## Limitations and safety
- This is not full browser automation: browser UI accessibility varies by device, browser, page and locale. Some controls are inaccessible and actions may fail.
- Jarvis does not run JavaScript, automate hidden content, bypass logins, enter passwords/payment details, submit forms, or silently install APKs. Review pages and confirm sensitive actions yourself.
- Accessibility must be manually enabled by the user in Android Settings. Android/secure pages may block interaction.
- Microphone listening starts only after the user taps the app; no always-on wake word is included.
- Release updates require a published GitHub Release and a compatible APK signature. If the signing key changes, Android will refuse an in-place update. The app does not download/install an APK in the background.
- Never put `GROQ_API_KEY` in the APK or source control. Use HTTPS for the backend.

## Build
Requires JDK 17, Android SDK platform 35, and Gradle 8.9:

```bash
cd android
gradle :app:assembleDebug
```

APK: `android/app/build/outputs/apk/debug/app-debug.apk`.

For a physical phone, configure the reachable HTTPS backend:

```bash
gradle :app:assembleDebug -PAPI_BASE_URL=https://YOUR_HTTPS_BACKEND/
```

## Backend

```bash
cd backend
python -m venv .venv
source .venv/bin/activate  # Windows: .venv\Scripts\activate
pip install -r requirements.txt
export GROQ_API_KEY="your-secret-key"
uvicorn app:app --host 0.0.0.0 --port 8000
```

## Install and use
1. Install the APK and grant microphone access.
2. Enable Jarvis AI under Android Settings → Accessibility.
3. Configure/run the HTTPS backend.
4. Tap the reactor, speak, and review the action before any sensitive webpage operation.
5. Publish a GitHub Release with a version tag (for example `v1.2.0`) for the update checker to detect.
