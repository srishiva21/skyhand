# Skyhand Architecture & Design Decisions

Skyhand (`io.skyhand.android`) uses a **hexagonal (ports-and-adapters) architecture** enforced in CI so every production Kotlin file stays **<= 400 lines**, pure core logic achieves **60%+ unit test coverage** on the JVM without an emulator, and the R8-optimized release APK stays fast and lightweight (under a **15 MB** bloat guard, currently `~2.4–2.9 MB` with crisp high-res multi-density icons).

---

## System Diagram

```mermaid
flowchart TD
    subgraph UI["UI Layer (Android Views + ViewModel)"]
        MA["MainActivity (<370 LOC)"] --> VM["MainViewModel"]
        MA --> HS["HomeScreen"]
        MA --> AS["AiSettingsScreen"]
        MA --> SS["SafetyScreen"]
        MA --> MS["MemoryScreen"]
        MA --> SW["SetupWizardView + SetupAiStepView"]
    end

    subgraph Core["Hexagonal Core (Pure Kotlin, JVM-Testable)"]
        ENG["OpenSkyEngine (Facade)"] --> VC["VoiceAndLiveController"]
        ENG --> AX["ActionExecutor"]
        ENG --> CC["CaptureCoordinator"]
        ENG --> AG["ActionGuard + CostClassifier + PrivacyShield"]
    end

    subgraph Ports["Ports (Interfaces)"]
        P1["UiController"]
        P2["ScreenSource"]
        P3["SystemLauncher"]
        P4["OverlayBridge"]
        P5["SpeechOutput"]
    end

    subgraph Adapters["Android Platform Adapters"]
        ACC["SkyAccessibilityService + AccessibilityTreeExtractor"]
        CAP["ScreenCaptureService + CaptureClipRecorder"]
        OV["SkyOverlayService + FloatingPillView + ApprovalOverlay"]
        TTS["LocalTtsEngine / AudioEngine / OnDeviceSpeechEngine"]
    end

    VM --> ENG
    AX --> P1 & P2 & P3 & P4
    CC --> P2 & P4
    VC --> P5
    P1 -.-> ACC
    P2 -.-> CAP
    P4 -.-> OV
    P5 -.-> TTS
```

---

## Architecture Decision Records (ADRs)

### ADR-1: Programmatic Android Views over Jetpack Compose
- **Context**: Skyhand renders both standard Activity screens and three separate `WindowManager` system overlays (`FloatingPillView`, `PointerOverlay`, `ApprovalOverlay`) while targeting budget Android 8.0+ (`minSdk 26`) devices.
- **Decision**: Use lightweight Android `View` / AppCompat primitives wrapped in `UiKit` instead of Jetpack Compose.
- **Consequences**: Saves ~4–6 MB of APK size, avoids Compose `WindowManager` lifecycle friction inside background `Service`s, cold-starts in <300 ms on 2 GB RAM devices, and remains testable on the JVM via Robolectric.

### ADR-2: Zero On-Device LLM / Whisper Bundles
- **Context**: Bundling a 1–3 GB quantized vision-language model or Whisper model causes thermal throttling, OOM kills, and multi-second UI freezes on mid-range and older Android phones.
- **Decision**: Combine a **<1 ms pure-Kotlin local command & Shortcut engine** + Android's built-in `SpeechRecognizer` / `TextToSpeech` with **bring-your-own cloud or self-hosted LAN/HTTPS models** (Ollama, LM Studio, vLLM, Gemini, OpenAI, OpenRouter, DeepSeek, Vercel).
- **Consequences**: Works smoothly on a 2018 phone, keeps the APK lightweight & fast (`~2.4–2.9 MB` with crisp multi-density assets), and still gives users 100% free & private AI when paired with self-hosted Ollama.

### ADR-3: Separate Window Surface & Physical-Tap Enforcement for Approvals
- **Context**: An AI viewing untrusted web pages or chat messages is vulnerable to indirect prompt injection.
- **Decision**:
  1. Host `ApprovalOverlay` on a separate `WindowManager` surface from `FloatingPillView` with a **400 ms click-jacking guard** and **24s fail-closed countdown**.
  2. Forbid voice `"Allow"` for `pay`, `delete`, `run`, `unknown`, and unnamed coordinate taps—requiring a **physical finger tap**.
  3. Reveal zero-width and bidirectional Unicode characters (`<U+200B>`, `<U+202E>`) in quoted approval previews.
  4. Enforce a **20-task new-user safety guard** before `ReviewMode.NEVER` can be enabled, and reset `NEVER -> MATTERS` whenever the AI provider changes.
