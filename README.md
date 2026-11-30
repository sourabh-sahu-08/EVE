# EVE — Native Android Personal AI Voice Assistant

[![Android](https://img.shields.io/badge/Platform-Android%207.0%2B%20(API%2024%2B)-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.3.20-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/UI-Jetpack%20Compose%20(BOM%202026.03.01)-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
[![Architecture](https://img.shields.io/badge/Architecture-MVVM%20%2B%20Clean%20Architecture-00E5FF)](https://developer.android.com/topic/architecture)

**EVE** is a native, futuristic personal AI voice assistant for Android, engineered with a premium cyberpunk visual identity, fluid reactive animations, and a decoupled Clean Architecture.

- **Wake Phrase**: *"Hey Eve"*
- **Package**: `com.eve.assistant`
- **Minimum SDK**: API 24 (Android 7.0 Nougat)
- **Target SDK**: API 37

---

## 🌌 Visual Design & UI Architecture

EVE is designed to feel like an ambient, highly responsive personal AI rather than a standard chatbot:

- **Deep Space Palette**: Deep black (`#030712`) and midnight navy (`#070C1B`) canvases paired with electric cyan (`#00E5FF`) and cyber violet (`#7C4DFF`) accents.
- **Dynamic Glowing AI Orb**: Custom multi-layered Compose `Canvas` drawing concentric breathing pulses, orbital particle rings, and audio shockwaves driven by a strict 5-state finite state machine (`IDLE`, `LISTENING`, `THINKING`, `SPEAKING`, `ERROR`).
- **Glassmorphism Design System**: Reusable translucent glass cards (`GlassCard`) with subtle hairline gradient borders and backdrop blur accents.
- **Zero-Dependency Vector System**: 20+ handcrafted native Compose `ImageVector` definitions (`EveIcons`) ensuring clean builds without bloated external icon bundles.

---

## 📱 Application Screens (Phase 1)

1. **Home Screen (`HomeScreen.kt`)**:
   - Central reactive glowing AI orb with dynamic breathing, listening ripples, thinking orbit rings, and speaking harmonics.
   - Real-time connection status pill with pulsing LED indicator and latency readout.
   - Interactive 9-bar sound-wave frequency equalizer (`WaveformVisualizer`).
   - Tactile floating microphone interaction button (`MicInteractionButton`) with ambient glow aura.
   - Conversation preview card and top navigation shortcuts.

2. **Conversation History (`HistoryScreen.kt`)**:
   - Search bar with instant query filtering.
   - Category filter chips (`ALL`, `TODAY`, `FAVORITES`).
   - Clean empty state and structured message cards.

3. **Assistant Settings (`SettingsScreen.kt`)**:
   - Navigation hub for voice and privacy configurations.
   - Interaction toggles (Wake-word detection, haptic feedback, continuous listening).
   - System diagnostics and latency telemetry panel.

4. **Voice Settings (`VoiceSettingsScreen.kt`)**:
   - Persona selection cards (`Nova`, `Echo`, `Sol`, `Aura`).
   - Real-time speech rate slider (0.5x – 2.0x).
   - Pitch adjustment slider (0.75x – 1.5x).
   - Ambient noise isolation toggle.

5. **Privacy & Permissions (`PrivacyPermissionsScreen.kt`)**:
   - Granular Android runtime permission status (`RECORD_AUDIO`, `POST_NOTIFICATIONS`).
   - Local conversation data controls and privacy guidance.

---

## 🏗️ Architecture & Package Structure

```text
com.eve.assistant/
├── MainActivity.kt                  # Edge-to-edge entry point
├── navigation/
│   ├── NavigationKeys.kt            # Type-safe Navigation3 screen keys
│   └── Navigation.kt                # NavDisplay backstack & animated transitions
└── ui/
    ├── components/                  # Reusable atomic design components
    │   ├── EveIcons.kt              # Native ImageVectors
    │   ├── EveTopAppBar.kt          # Status bar insets & actions
    │   ├── GlassCard.kt             # Translucent glassmorphism containers
    │   ├── GlowingOrb.kt            # High-performance Canvas AI orb
    │   ├── MicInteractionButton.kt  # Glowing tactile action button
    │   ├── StatusPill.kt            # Live telemetry indicator
    │   └── WaveformVisualizer.kt    # Dynamic audio equalizer
    ├── history/                     # History screen, ViewModel, and UiState
    ├── home/                        # Home screen, ViewModel, and UiState
    ├── settings/                    # Settings, Voice, and Privacy screens
    └── theme/                       # Color, Type, and EVETheme tokens
```

---

## 🛠️ Building & Verification

### Prerequisites
- JDK 17+ (configured via `JAVA_HOME` or toolchain)
- Android SDK (API 24 to 36)

### Build Commands
```powershell
# Run all unit tests
.\gradlew.bat testDebugUnitTest

# Assemble debug APK
.\gradlew.bat assembleDebug

# Install on connected device/emulator
.\gradlew.bat installDebug
```

### Verification Status
- **Android**: `:app:compileDebugKotlin`, `testDebugUnitTest`, and `:app:assembleDebug` passed on 2026-11-30. The debug APK is 72,953,479 bytes.
- **Backend**: `npm test` passed (12/12) and `npm run build` passed.
- **Physical device**: ADB found no connected devices. No Moto G64 integration or locked-screen tests were performed.
- **Wake phrase**: sherpa-onnx supports custom open-vocabulary keywords, but the bundled GigaSpeech weights have no model-specific redistribution grant in this repository. No detection performance claims are made.

See [ENGINEERING_AUDIT.md](ENGINEERING_AUDIT.md) for the takeover inventory, verification details, known gaps, and security findings. Test/build output verifies compilation and host unit tests; it does not establish microphone accuracy or real Android tool behavior.

---

## 🗺️ Project Roadmap

- [x] **Phase 0: Android foundation** — Gradle/Kotlin/Compose app foundation and Android manifest.
- [x] **Phase 1: Compose UI** — Home, history, settings, voice, and privacy screens.
- [x] **Phase 2: Speech and TTS** — Android SpeechRecognizer and TextToSpeech integrations.
- [x] **Phase 3: Multi-provider AI** — Express/TypeScript backend for Groq, Gemini, OpenRouter, and Ollama, with zero-cost model allowlisting and usage persistence.
- [~] **Phase 4: Always-on wake word** — sherpa-onnx offline keyword spotter and microphone foreground service are implemented; confidence handling, model provenance/licensing, and physical accuracy remain unverified.
- [~] **Phase 5: On-device tools** — Explicit local intent/tool classes cover device information, app/settings/website launches, alarms, sharing, notes, and scheduled notifications. Android action and notification delivery need Moto G64 verification.
- [~] **Phase 6: Conversation memory and usage** — Conversation history persists locally, and separate user-approved semantic memories support edit/delete/export/clear with lexical retrieval. Backend usage metrics persist to JSON; app restart and physical-device persistence still need validation.

`[~]` means implemented in part with the listed limitations. Semantic memories are opt-in and separate from conversation history. Voice reminders accept a relative time or `YYYY-MM-DD HH:MM` local time and support cancel/reschedule of the next pending reminder. Android may defer delivery; notification delivery and reboot restoration still need physical-device validation. See [ENGINEERING_AUDIT.md](ENGINEERING_AUDIT.md) for detail and setup.

## Backend connection

In Settings, use `http://127.0.0.1:3000` with USB debugging after running `adb reverse tcp:3000 tcp:3000` on the laptop. For development Wi-Fi, configure a private LAN URL in Settings and configure `backend/.env` with `HOST=0.0.0.0` plus a strong `EVE_API_KEY`; access is refused over LAN without a key. Android stores the device's personal key encrypted in Android Keystore. The debug build permits HTTP development addresses; production builds require HTTPS for non-loopback endpoints. Keep the backend behind a trusted network/firewall.
