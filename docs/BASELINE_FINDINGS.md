# Baseline findings from `main`

Verified repository: `amrish369/jarvis-ai-android`, default branch `main`.

## Confirmed existing implementation
- Native Kotlin app uses package/application ID `com.amrish.jarvis`.
- Android voice input currently uses user-triggered `SpeechRecognizer`.
- TextToSpeech feedback is present.
- Accessibility service supports text click, focused-field typing, tap, swipe helper and global actions.
- `AppCatalog` discovers launcher apps and applies a conservative denylist.
- Current backend is a one-action Groq JSON planner.
- Android build config compiles `API_TOKEN` into `BuildConfig.API_TOKEN`; APK constants are extractable. Remove this static-token design before production.
- GitHub Actions workflow builds a debug APK and passes `JARVIS_API_TOKEN` into Gradle environment.
- README still describes FastAPI as gateway while Android Gradle and CI point to a Cloudflare Worker. Documentation and deployed Worker contract need reconciliation.
- The Worker source was not yet inspected; no claim is made about its authentication or implementation.

## Current limitations confirmed in README/source
- Hey wake word / always-on foreground service absent.
- Autonomous multi-step planning and persistent task state absent.
- End-to-end task verification absent.
- Accessibility cannot guarantee control of every app/screen.
- Financial app denylist is conservative, not comprehensive.

## Access limitation
The connected GitHub integration returned HTTP 403 `Resource not accessible by integration` for branch creation and file creation, despite repository metadata and file reads being available. No remote changes were made. Apply this local patch only after checking for local changes and obtaining a GitHub connection with repository Contents write permission.
