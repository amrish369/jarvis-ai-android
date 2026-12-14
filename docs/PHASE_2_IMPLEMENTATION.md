# Phase 2 implementation — wake phrase, browser, planner, memory

## Added source modules
- `agent/TaskPlan.kt`: strict bounded plan parser (1–8 steps).
- `agent/TaskPlannerApi.kt`: client for `/v1/plan`.
- `agent/TaskOrchestrator.kt`: sequential executor with confirmation, cancellation and verification interfaces.
- `browser/BrowserActivity.kt` + `BrowserAgent.kt`: in-app WebView browser, HTTPS-only navigation, local financial-host blocking, page text extraction and user-approved text interaction helpers.
- `memory/MemoryStore.kt` + `MemoryActivity.kt`: usable local SQLite memory screen with AES-GCM encryption using Android Keystore; excludes common credential/secret terms; supports list/delete/clear.
- `voice/WakeWordService.kt`: opt-in microphone foreground service with visible persistent notification and stop action; recognizes wake phrases through Android SpeechRecognizer.
- `security/ActionPolicy.kt`: shared local financial package/domain deny policy.
- Backend `/v1/plan`: bounded multi-step planner with strict action validation and explicit confirmations for text entry, clicks and taps.

## Important limitations
1. Wake phrase mode uses the Android speech-recognition provider, not a dedicated offline hotword model. It may require network, may be throttled by Android/OEM battery management, and may stop unexpectedly. The notification is visible and the user can stop it. Start it only while the app is visible and microphone permission is granted.
2. Browser automation is intentionally constrained. Browsing supports HTTPS only. Known financial host patterns are blocked. DOM interactions are exposed as native helper methods and must be invoked only after user approval. This is not a universal Chrome automation agent and does not bypass CAPTCHA, login, MFA or website access controls.
3. MainActivity includes a task-plan preview and a human-in-the-loop runner. Each step marked sensitive requires approval, and every dispatched step requires the user to confirm the observed result before the next step. `AndroidStepExecutor` supports the existing allowlisted Android actions plus safe HTTPS browser opening. This is not autonomous visual verification; user confirmation is the verification signal.
4. Memory is local-only; there is no cloud sync. The Keystore key can become unavailable after app data reset or device credential changes, making old ciphertext unreadable.
5. Financial app/domain detection is heuristic and cannot classify every app/site globally. Unknown targets should be treated as untrusted for automation.
6. `TaskPlannerApi` is added but the current MainActivity command path remains the legacy single-action path. A UI approval screen and a concrete device executor must be wired before the planner can execute plans end-to-end.

## Production security blocker
The existing Gradle build injects `API_TOKEN` into `BuildConfig`. This is extractable from the APK. Do not use a permanent secret in an APK. Before public release, replace it with device enrollment and short-lived revocable tokens or a user-authenticated session. The Cloudflare Worker was not inspected or deployed in this bundle.

## Verification required
- Run `pytest -q backend/tests`.
- Build with JDK 17 and Android SDK 35 using GitHub Actions.
- Install on the Samsung device and verify permissions, foreground service behavior, WebView, financial-domain blocking, and accessibility actions.
- Test Android 14/15 microphone foreground service restrictions and OEM battery optimization.

7. MainActivity now exposes browser, wake-phrase, memory and task-plan preview controls. The planner can now execute supported steps through `AndroidStepExecutor`; sensitive steps require per-step approval and all steps require user verification before continuing.
8. The `/v1/plan` endpoint exists only in the local FastAPI adapter in this source. The production Cloudflare Worker has not been inspected or upgraded; production planner calls will fail until the same contract is implemented there.
