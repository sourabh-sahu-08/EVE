# EVE engineering takeover audit

Audit date: 2026-11-30  
Workspace: `D:\EVE`  
Branch: `main`

This inventory was made against the checked out source. Existing working-tree changes were preserved. No reset, cleanup, checkout, or secret-value inspection was performed.

## Repository state and previous work

Recent commits:

- `23ba536 feat(phase4): implement always-on Hey Eve wake word engine with sherpa-onnx foreground service`
- `94419c5 feat(core): complete Phase 2 audio pipeline and Phase 3 zero-cost multi-provider AI infrastructure`
- `34d8497 feat(ui): complete Phase 1 UI and visual identity for EVE assistant`

At takeover, the worktree already contained modifications to the manifest, navigation, API/model/repository code, Home/History/Settings UI and ViewModels, plus untracked local-memory, tools, usage-dashboard and test files. These pre-existing edits remain intact. `.env` and `backend/data/` are ignored by Git. Only the non-secret `DATA_DIR` and `ZERO_COST_MODE` settings were read from `.env`; no key values were read or printed. The first backend test run wrote two sample usage records to the configured data directory because the existing test constructed the production repository. Those two exact records were removed and the derived totals were restored from the remaining records; the test has since been changed to use an isolated temp directory. The quota file and other usage records were left intact.

The previous commits contain the Compose UI, speech/TTS integration, multi-provider backend, and sherpa-onnx wake-word service. The current uncommitted work adds or changes the local assistant tools, persistent conversation store, usage screen, History/Home/Settings wiring, and related tests. Git history and working-tree contents do not establish which individual edited each file.

## Phase inventory

| Phase | Source evidence | Status |
| --- | --- | --- |
| 0 — Android foundation | Kotlin/Compose Gradle app, API 24 minimum, target/compile SDK 37 | Present; compile and package tasks pass. |
| 1 — Compose UI | Home, archive/history, settings, voice, privacy screens and navigation | Present; no UI instrumentation run in this audit. |
| 2 — Speech and TTS | Android `SpeechRecognizer`, `TextToSpeech`, audio abstractions | Present; no physical microphone/TTS test available. |
| 3 — AI providers | Express/TypeScript routes and Groq, Gemini, OpenRouter, Ollama providers | Present; backend unit tests/build pass. Network/provider interaction was not exercised. |
| 4 — Wake word | sherpa-onnx 2.0.3, ONNX encoder/decoder/joiner, phrase file, `AudioRecord`, microphone FGS, notification stop action and reboot reminder | Implemented, not validated on hardware. The model is general English Zipformer/GigaSpeech with a keyword phrase file; no EVE-specific training or measured “Hey Eve” accuracy is supplied. The engine returns a keyword event and the service passes a hard-coded `1.0` to the confidence/debounce gate, so the gate does not measure model confidence. No model card/license for the shipped ONNX weights is present in the workspace. sherpa-onnx's Apache 2.0 code license does not itself establish the weights' license. |
| 5 — Android tools | Deterministic classifier, tool catalog/executor, device info/action/productivity implementations | Local tool path is integrated into HomeViewModel. Every classified local intent must map to a `ToolRegistry` entry; the Android factory checks each entry's declared permissions before execution. Connectivity now declares/checks `ACCESS_NETWORK_STATE`, a normal install-time permission. Unit tests use fakes; they do not verify Android intents, app visibility, actual alarm creation, or device APIs on the Moto. Alarms/settings/app launches/URL/share operations and destructive note clearing ask for verbal confirmation. History row deletion and clear-all now have confirmation dialogs. Notes are local text records; “reminders” are not scheduled notifications. |
| 6 — Memory and usage | SharedPreferences conversation history (50 sessions), up to 10 recent pairs sent as context, JSON backend usage/quota persistence, provider dashboard | Partial. History save/load/favorite/clear/edit/delete/export and prompt-history construction exist. Context is read from the store per request so edits/deletes/clear affect subsequent prompts. A distinct user-managed semantic memory feature is absent. New history has date-bearing timestamps; legacy time-only sessions do not appear in the TODAY filter. Backend usage records provider/model/token counts and persists them. The dashboard no longer shows a fabricated $0/₹0 spend; provider billing data is unavailable. |

## Verification performed

| Command | Result |
| --- | --- |
| `./gradlew.bat :app:compileDebugKotlin` | Passed after the wake-lock change. |
| `./gradlew.bat testDebugUnitTest` | Passed; current XML reports contain 50 tests across six suites, 0 failures/errors/skips. |
| `./gradlew.bat :app:assembleDebug` | Passed and generated a fresh debug APK after the manifest change. |
| `npm test` in `backend/` | Passed: 12 tests, 0 failures, including JSON usage/quota persistence after repository re-instantiation. Test data uses a temporary directory. |
| `npm run build` in `backend/` | Passed (`tsc`). |

Debug APK exists at `app/build/outputs/apk/debug/app-debug.apk` (about 69.5 MiB); its archive listing is readable. ADB is available in the Android SDK, but `adb devices -l` returned an empty device list. No device install or runtime smoke test was possible. These results are compilation and host-side unit tests, not proof of working microphone, wake phrase, Android intents, lock-screen behavior, or Moto G64 compatibility. Android SharedPreferences persistence across a process restart was inspected in source but not instrumented on a device.

## Wake-word and Android lifecycle findings

- `OfflineWakeWordEngine` loads ONNX assets from `app/src/main/assets/kws/` and performs inference locally. There is no code path that sends idle audio to the backend; audio is read by the microphone foreground service.
- `WakeWordAudioCapture` owns `AudioRecord` on a worker thread and stops/releases it during pause/destroy before the speech-recognizer handoff.
- `WakeWordService` declares microphone foreground-service type, holds a partial wake lock, uses a persistent notification with Stop Listening, and observes runtime microphone permission errors.
- `BootReceiver` posts a reminder and requires a user tap to restart. It does not start the microphone service directly at boot. Android 15 background-start rules and locked-screen operation still require hardware verification.
- The wake lock previously expired after one hour while the foreground notification/service could remain active. It now stays held while the explicitly enabled service runs and is released on service destruction.
- “Genuine offline detection” is supported by the local inference implementation, but recognition quality, false-positive rate, missing keyword behavior, OEM battery restrictions, TTS resume, and real device lifecycle are unverified.
- The custom phrase is `▁HE Y ▁E VE`; this is supplied to the general keyword spotter as token pieces. No standalone custom-trained “Hey Eve” model was found.

## Tools, memory, privacy, and security findings

- Tool unit tests validate the classifier, confirmation queue, and fake performers. Android implementations use explicit intents and system APIs rather than shell execution or generated code. Test results do not mean those intents were launched on a phone.
- Conversation data is stored in app SharedPreferences, capped at 50 sessions, and read to provide recent context. The store has no encryption layer. The manifest previously allowed Android backup while the backup rules did not exclude this preference file; `allowBackup` is now disabled so local conversation data is not included in app backup/transfer.
- The earlier cloud-sync and anonymous-telemetry switches only changed UI state; no sync/telemetry implementation or request gate existed. They have been removed and replaced with an explanation that requests send the latest 10 saved exchanges to the configured provider, while saved history remains in app-private storage.
- The backend uses `backend/.env` for provider keys, masks configured keys in startup status output, and `.gitignore` excludes `.env`, local data, build outputs, and APKs. No key was found in tracked Android source during this audit. Secret values were not inspected.
- `ZERO_COST_MODE=true` is confirmed in the local backend environment and defaults on in code. It blocks model IDs outside a static allowlist; OpenRouter calls additionally require `:free`. This is an application-level model check, not a hard provider billing ceiling. Several listed models and stated rate tiers need periodic verification. A provider key associated with billing could incur costs outside a free allowance; the app cannot verify the account's billing state. The dashboard now labels billing data as unavailable instead of displaying a fixed zero.
- The allowlist includes identifiers whose current catalog status is time-sensitive. For example, the current Groq model page presents a nonzero token price for Qwen 3.8 27B; a free-tier limit and a zero-priced model are different claims. Current OpenRouter pages verify some listed `:free` variants such as Nemotron 3.5 Lightning and Ling 3.2 Flash, while every allowlist entry still needs endpoint-level verification.
- OpenRouter's current free Nemotron endpoint displays a notice against sending confidential information or personal data. EVE can send conversation context to that fallback provider, so users should avoid sending sensitive details when that provider may be selected.
- Express CORS is unrestricted. Backend authentication is optional (`EVE_API_KEY`); the default host is `0.0.0.0`. Request validation checks for a nonempty message but does not bound history length/content or validate numeric token/temperature ranges. For a server reachable on a LAN, configure an API key and restrict network access; validation hardening remains unfinished.
- Android has no `EVE_API_KEY` setting/header implementation, so enabling backend master-key authentication will make the current app's requests fail with 401. The API client defaults to `127.0.0.1:3000`, which points to the phone itself on a physical device; the development cleartext exceptions do not cover a laptop's LAN address. Real-device backend use needs a reachable HTTPS endpoint and an authentication design that does not embed provider or server secrets in the APK.
- Android network security blocks cleartext except loopback/emulator development addresses. The microphone is declared in the manifest and Android runtime permission remains required.
- `ConnectivityManager.activeNetwork` and `getNetworkCapabilities` require `ACCESS_NETWORK_STATE`; the manifest now declares it and the executor checks it against the registry before reading connectivity.

## Files changed in this takeover

- Updated `README.md` to correct the roadmap and report observed build/test/device status.
- Added this audit document.
- Updated `app/src/main/kotlin/com/eve/assistant/wakeword/WakeWordService.kt` so an enabled continuous listener does not silently lose its wake lock after one hour.
- Updated `app/src/main/AndroidManifest.xml` to disable Android backup for local conversation data.
- Added per-session conversation edit/delete/export, date-aware history filtering, and live prompt-context reads from the local store.
- Made backend usage tests use isolated temporary directories and added repository re-instantiation coverage for usage/quota persistence.
- Added confirmation before destructive note clearing and history deletion/clear-all.
- Replaced no-op sync/telemetry switches with a factual data-handling description.
- Removed the dashboard's hard-coded zero cost and guarantee claims; it now reports billing as unavailable.
- Enforced registered tool capabilities and declared Android permissions in the production `ToolExecutor` factory.

All pre-existing uncommitted changes listed above remain in the worktree.

## Remaining work and blockers

1. Install and test on a Moto G64 with Android 15: permissions, idle/no-network audio behavior, locked screen, app backgrounding, repeated wake/speech/TTS cycles, notification Stop, battery optimization, and reboot reminder/restart.
2. Establish the ONNX weights' license and provenance; obtain and evaluate a suitable dedicated or explicitly cleared keyword model if this model is inaccurate or not licensed for the intended distribution.
3. Decide whether “memory” should include separately managed facts in addition to conversation history. Android SharedPreferences process-restart persistence still needs instrumented/device verification.
4. Replace decorative privacy switches with controls that actually affect data handling, or relabel/remove them. Clarify that AI requests and recent context are sent to the configured provider.
5. Re-verify each allowlisted model and provider's free terms, remove stale/paid entries, and avoid presenting unmeasured zero cost as provider billing data. Provider-side free tier/account eligibility cannot be guaranteed by this code alone.
6. Tighten backend request validation, CORS, and deployment authentication defaults before exposing the service beyond a trusted local network.

## Final stabilization update — 2026-11-30

The original working tree was preserved. Latest verification after implementation: Android Kotlin compilation and APK assembly pass; Android unit tests report 51 passed / 0 failed. Backend tests report 12 passed / 0 failed and TypeScript build passes. The debug APK is `app/build/outputs/apk/debug/app-debug.apk` (73,056,793 bytes). ADB reports no connected device.

### Connectivity and security

- Android Settings accepts a backend URL and personal EVE backend key, tests `/health`, and encrypts the key using an Android Keystore AES-GCM key. The API client reads saved values for requests.
- Default endpoint is `http://127.0.0.1:3000`. USB setup: start the backend on the laptop, connect USB debugging, run `adb reverse tcp:3000 tcp:3000`, and use the default URL.
- For Wi-Fi development set `.env` to `HOST=0.0.0.0` and configure a strong `EVE_API_KEY`; enter the laptop's private IP in Settings. Without a key, a requested `0.0.0.0` bind is forced to `127.0.0.1`. Configured authentication covers `/`, `/health`, and APIs. CORS is disabled by default. Chat input and history have size/type bounds.
- Android debug builds allow HTTP development URLs. Release builds keep cleartext disabled for LAN hosts; production requires HTTPS. No provider credentials were added to Android source or APK. Existing `.env` and `backend/data/` were preserved and ignored by Git.
- `ZERO_COST_MODE` was not changed; `.env.example` remains `true`. No paid provider or fallback was added. Provider allowlist eligibility can change and needs regular verification.

### Semantic memory and reminders

- Semantic memory is distinct from conversation history. Users explicitly add facts in Settings. Editing, deletion, clipboard export, and confirmed clear-all are supported. Matching is local word overlap; only relevant approved facts are added to request context. No paid embeddings or external vector store are used.
- Reminders use `AlarmManager.setAndAllowWhileIdle`, local notifications, and persistent local schedules. Voice input accepts relative time (for example, “remind me to stretch in 20 minutes”) or a local `YYYY-MM-DD HH:MM` date. Commands cancel or reschedule the next pending reminder. Notification permission is checked and can be requested in Settings. Android may defer delivery; no device delivery/reboot test was possible.

### Wake-word status

- sherpa-onnx documents open-vocabulary keyword spotting and supplying phrases without retraining; the token file encodes the phrase as `▁HE Y ▁E VE` ([official KWS documentation](https://k2-fsa.github.io/sherpa/onnx/kws/index.html)). The bundled model is a GigaSpeech KWS Zipformer.
- The model weights have no model-specific redistribution grant in this repository. sherpa-onnx's code license does not itself clear weights; see the [upstream license clarification issue](https://github.com/k2-fsa/sherpa-onnx/issues/4235). Redistribution is therefore not cleared.
- Any keyword result is currently mapped to synthetic confidence `1.0`; the gate debounces but does not measure acoustic confidence. No latency, false-positive/negative, locked-screen, or Moto G64 test was run. Wake detection is not declared complete.
- Source inspection shows wake `AudioRecord` is released before detection is emitted; the voice manager starts SpeechRecognizer and TTS completion requests wake capture resume. Exclusive mic ownership, resource leaks, and deadlocks remain unverified on-device.

### APK breakdown

Compressed APK: native libraries 56,110,764 B (10 libraries across arm64-v8a and armeabi-v7a), DEX 11,788,707 B, KWS models 4,250,865 B, other 512,721 B, resources 49,108 B. KWS assets total 5,232,499 B uncompressed: encoder 4,000,908 B, decoder 1,063,189 B, joiner 163,380 B, and text assets 5,022 B. The five KWS assets appear once each. ONNX Runtime and sherpa JNI/C API libraries dominate; native libraries are duplicated per ABI.

Safe candidates: ABI-specific APKs/app bundles (arm64-only saves about 25.5 MB but removes 32-bit support), R8 and resource shrinking in a tested release, and inspection of optional sherpa AAR libraries. Keep required wake assets. DEX figures are from the debug APK; release shrinking has not been measured.

### Physical Moto G64 verification remains

No device was connected. Launch, live backend check and AI request, TTS, Android tools, process-restart memory persistence, reminder delivery/cancel/reschedule/reboot, wake accuracy/latency, locked-screen behavior, full audio handoff, and notification Stop all still require Moto G64 verification. No physical integration result is claimed.
