<p align="center">
  <img src="docs/brand/banner.svg" alt="Skyhand — Open-Source Android AI Agent" width="100%" />
</p>

<p align="center">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-4CE0B3?style=flat-square" alt="MIT License" /></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B%20(API%2026--35)-66D7FF?style=flat-square" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Release%20APK-~2.0%20MB%20(R8)-F3F7FF?style=flat-square" alt="APK Size ~2.0 MB" />
  <img src="https://img.shields.io/badge/UI%20Languages-EN%20%7C%20HI%20%7C%20ES%20%7C%20PT--BR%20%7C%20ID-1763E6?style=flat-square" alt="5 UI Languages" />
</p>

# Skyhand for Android

**The ~2.0 MB open-source AI agent that operates your Android phone — any model, your own key or free local Ollama server, and nothing risky without your finger tap.**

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
| **Open Source** | ✅ MIT | ❌ Proprietary | ✅ Open source |
| **Choose any model / self-host Ollama** | ✅ 11 modes + Ollama | ❌ Vendor-locked | 🟡 Usually requires PC + ADB |
| **Standalone consumer APK on Android 8+** | ✅ **~2.0 MB** | 🟡 Newer devices | ❌ Laptop Python environment |
| **Offline `<1 ms` local commands & Shortcuts** | ✅ Built in | 🟡 Limited | ❌ Cloud round-trip per step |
| **Physical-tap payment & delete guard** | ✅ Separate surface | 🟡 Varies | ❌ None |

---

## Install & 3-Minute Quickstart

1. **Install**: Download the signed APK from **GitHub Releases** (or add the repo URL in **Obtainium**; F-Droid & IzzyOnDroid metadata included in [`fastlane/`](fastlane/)).
2. **Android 13–15 Sideload Tip**: If Android greys out the Accessibility switch with *"Restricted setting"*, tap **🔓 Open App Info** inside Skyhand → tap **⋮** (top right) → **Allow restricted settings**, then enable **Accessibility**.
3. **Choose Your Mode**: Start with **Offline commands**, connect **Free & private Ollama** ([setup guide](docs/providers-and-ollama.md)), or paste an API key.

### Safety Note on Prompt Injection
Web pages and messages on screen can contain misleading instructions aimed at AI agents. Skyhand frames screen content as untrusted data and blocks `pay` / `delete` / `send` / `run` actions behind approval, while default **"When it matters"** mode allows routine navigation taps. When browsing untrusted pages, you can switch **Safety → When to ask** to **"Every tap and text entry"**. See our full [Threat Model](docs/threat-model.md) and [Privacy Policy](PRIVACY.md).

---

## Documentation

- 📘 [User Guide & Voice Commands Cheat Sheet](docs/user-guide.md)
- 🏠 [Connecting Ollama, LM Studio & Cloud Providers](docs/providers-and-ollama.md)
- 🔧 [Android 13–15 & OEM Troubleshooting (Samsung, Xiaomi, OnePlus)](docs/oem-troubleshooting.md)
- 🏗 [Hexagonal Architecture & ADRs](docs/architecture.md)
- 🛡 [Threat Model](docs/threat-model.md) · [Privacy Policy](PRIVACY.md) · [Security Policy](SECURITY.md)
- 🧪 [4-Device Hardware Smoke Matrix & SUS Usability Kit](docs/qa-device-checklist.md)
- 🚀 [Landing Page](docs/index.html) · [Marketing & Launch Kit](docs/marketing/launch-kit.md)

---

## Build & Verify From Source

```powershell
# Enforce <=400 LOC file budget, Detekt, JVM + Robolectric tests, 60%+ Kover coverage & strict Lint
.\gradlew.bat verifyFileLineBudget detekt testDebugUnitTest koverVerify lintDebug --no-daemon

# Build Debug + R8 Release APKs and verify <= 2.5 MB size budget
.\gradlew.bat assembleDebug verifyApkSizeBudget --no-daemon
```

---

## Credits & License

Licensed under the [MIT License](LICENSE).  
Skyhand is an independent Android evolution and port inspired by **Opensky** (MIT, Copyright © 2026 Saad Kamal and Opensky contributors). See [NOTICE.md](NOTICE.md) for full upstream and third-party open-source attributions.
