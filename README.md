<p align="center">
  <img src="docs/brand/banner.jpg" alt="Skyhand — Any AI. Your phone. Your rules." width="100%" />
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache--2.0-4CE0B3?style=flat-square" alt="Apache-2.0 License" /></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026--35)-66D7FF?style=flat-square" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Release%20APK-~2.5--3%20MB%20(R8%20%2B%20ArtProfile)-F3F7FF?style=flat-square" alt="Lightweight R8 APK" />
  <img src="https://img.shields.io/badge/UI%20Languages-EN%20%7C%20HI%20%7C%20ES%20%7C%20PT--BR%20%7C%20ID-1763E6?style=flat-square" alt="5 UI Languages" />
</p>

<p align="center">
  <a href="https://github.com/srishiva21/skyhand/releases/latest"><img src="https://img.shields.io/badge/Download%20APK-GitHub%20Releases-1763E6?style=for-the-badge&logo=android&logoColor=white" alt="Download Skyhand APK" /></a>
</p>

# Skyhand for Android

**The lightweight, fast-first open-source AI agent that operates your Android phone — any model, your own key or free local Ollama server, and nothing risky without your finger tap.**

---

## Why Skyhand?

- ⚡ **Instant Offline Commands (`<1 ms`)** — Say *"scroll down"*, *"open calculator"*, *"show numbers"* → *"click 3"*, *"set alarm 07:30"*, *"set timer 5 minutes"*, or *"flashlight on"* with zero cloud calls.
- 🏠 **Any AI — Including Free Self-Hosted Ollama** — Connect your own **Ollama / LM Studio / vLLM** vision server, or paste your own API key for **Google Gemini (Live & HTTP)**, **OpenAI (Responses & Realtime)**, **OpenRouter (Standard & Live)**, **DeepSeek**, **Vercel AI Gateway**, or **TrustedRouter**.
- 🛡 **Tap-to-Approve Safety Brakes** — Payments, deletions, commands, and blind taps always pause on a separate floating approval window (400 ms click-jack guard, 24s fail-closed countdown, voice *"Allow"* refused).
- 🔒 **Zero Accounts, Zero Telemetry, Privacy Shield** — Keys are encrypted in **Android Keystore AES-256-GCM** (`allowBackup="false"`), cleartext HTTP is blocked outside loopback, and **Privacy Shield** automatically pauses capture on lock screens, banking apps, password managers, and 2FA apps.
- 📱 **Built for Every Android 8+ Phone** — No multi-GB on-device LLM bloat, automatic 3-minute idle WakeLock/Wi-Fi lock release, Quick Settings Tile, Digital Assistant summon, touch takeover, and double-press **Volume Down** emergency stop.

---

## How Skyhand Compares

| Capability | **Skyhand** | Built-in Phone Assistants | Research Agent Scripts |
|---|---|---|---|
| **Open Source** | ✅ Apache-2.0 *(MIT upstream credit)* | ❌ Proprietary | ✅ Open source |
| **Choose any model / self-host Ollama** | ✅ 11 modes + Ollama | ❌ Vendor-locked | 🟡 Usually requires PC + ADB |
| **Standalone consumer APK on Android 8+** | ✅ **Fast & lightweight** *(no LLM bloat)* | 🟡 Newer devices | ❌ Laptop Python environment |
| **Offline `<1 ms` local commands & Shortcuts** | ✅ Built in | 🟡 Limited | ❌ Cloud round-trip per step |
| **Physical-tap payment & delete guard** | ✅ Separate surface | 🟡 Varies | ❌ None |

---

## Download Prebuilt APK & Quickstart

1. **Download**: Grab the latest prebuilt APK from **[GitHub Releases](https://github.com/srishiva21/skyhand/releases/latest)** (or add `https://github.com/srishiva21/skyhand` in **Obtainium**; F-Droid / IzzyOnDroid metadata lives in [`fastlane/`](fastlane/)).
2. **Android 13–15 Sideload Tip**: If Android greys out the Accessibility switch with *"Restricted setting"*, tap **🔓 Open App Info** inside Skyhand → tap **⋮** (top right) → **Allow restricted settings**, then enable **Accessibility**.
3. **Choose Your Mode**: Start with **Offline commands**, connect **Free & private Ollama** ([setup guide](docs/providers-and-ollama.md)), or paste an API key.

### Safety Note on Prompt Injection
Web pages and messages on screen can contain misleading instructions aimed at AI agents. Skyhand frames screen content as untrusted data and blocks `pay` / `delete` / `send` / `run` actions behind approval, while default **"When it matters"** mode allows routine navigation taps. When browsing untrusted pages, switch **Safety → When to ask** to **"Every tap and text entry"**. See our [Threat Model](docs/threat-model.md) and [Privacy Policy](PRIVACY.md).

---

## Build From Source

For the complete step-by-step guide (fresh setup, Windows/macOS/Linux, Android Studio, Emulator without a phone, signing a release APK, and troubleshooting), see **[BUILDING.md](BUILDING.md)**.

### Quick Build (TL;DR)
- **Prerequisites**: **JDK 17** and **Android SDK 35** (`local.properties` with `sdk.dir=...` if `ANDROID_HOME` isn't set).
- **Android Studio**: Open folder → wait for Gradle Sync → **Build → Build APK(s)** (or **Run ▶** on a phone/emulator).
- **Command line (Windows PowerShell)**:
  ```powershell
  git clone https://github.com/srishiva21/skyhand.git
  cd skyhand
  .\gradlew.bat verifyFileLineBudget detekt testDebugUnitTest koverVerify lintDebug assembleDebug verifyApkSizeBudget --no-daemon
  ```
- **Command line (macOS / Linux)**:
  ```bash
  git clone https://github.com/srishiva21/skyhand.git
  cd skyhand
  chmod +x gradlew
  ./gradlew verifyFileLineBudget detekt testDebugUnitTest koverVerify lintDebug assembleDebug verifyApkSizeBudget --no-daemon
  ```
- **Outputs**: `app/build/outputs/apk/preview/app-preview.apk` (recommended — R8-optimized, fast, v1/v2/v3 signed, installable right away), `app/build/outputs/apk/debug/app-debug.apk`, and `app/build/outputs/apk/release/app-release-unsigned.apk` (sign with your own release key — see [BUILDING.md](BUILDING.md#6-build-a-signed-release-apk)).

---

## Documentation

- 🛠 [Complete Build From Source Guide (incl. Emulator & Signing)](BUILDING.md)
- 📦 [v1.2.0 Release Notes & Checksums](docs/releases/v1.2.0.md)
- 📘 [User Guide & Voice Commands Cheat Sheet](docs/user-guide.md)
- 🏠 [Connecting Ollama, LM Studio & Cloud Providers](docs/providers-and-ollama.md)
- 🔧 [Android 13–15 & OEM Troubleshooting (Samsung, Xiaomi, OnePlus)](docs/oem-troubleshooting.md)
- 🏗 [Hexagonal Architecture & ADRs](docs/architecture.md)
- 🛡 [Threat Model](docs/threat-model.md) · [Privacy Policy](PRIVACY.md) · [Security Policy](SECURITY.md)
- 🧪 [4-Device Hardware Smoke Matrix & SUS Usability Kit](docs/qa-device-checklist.md)
- 🚀 [Landing Page](https://srishiva21.github.io/skyhand/) · [Marketing & Launch Kit](docs/marketing/launch-kit.md)

---

## License & Credits

**Skyhand for Android** is licensed under the **[Apache License, Version 2.0](LICENSE)** (`Copyright 2026 srishiva21 and Skyhand Contributors`).

### Upstream Credit
Portions of Skyhand's cross-platform agent protocol, risk classifier, command parsing, workflow compiler, design tokens, and the 64×32 vision-probe test PNG were ported from **Opensky** (`Copyright (c) 2026 Saad Kamal and Opensky contributors`, **MIT License**). See [NOTICE.md](NOTICE.md) for the preserved upstream MIT license text and third-party Apache-2.0 library attributions.
