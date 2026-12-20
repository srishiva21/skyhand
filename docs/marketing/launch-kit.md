# Skyhand Marketing & Public Launch Kit

Everything needed to record the launch media and publish across communities over a 3-week rollout.

---

## 1. Locked Positioning & Messaging

- **One-liner**: *The lightweight, fast-first open-source AI agent that operates your Android phone — any model, your key or your own Ollama server, and nothing risky without your tap.*
- **Tagline**: *Any AI. Your phone. Your rules.*
- **Three Core Pillars**:
  1. **Model Freedom**: Run 100% free & private on your own Ollama/LM Studio server, or bring your own key from Gemini, OpenAI, OpenRouter, DeepSeek, or Vercel.
  2. **Zero-Latency Local Core**: Everyday actions (*scroll, open app, show numbers, alarms, timers, flashlight*) execute locally in under 1 ms without touching the cloud, even on a 2018 Android 8 phone.
  3. **Safety With Real Brakes**: Payments, deletions, and commands always pause on a separate hardware-enforced approval sheet (voice `"Allow"` refused), backed by Privacy Shield on banking/password apps and a double-press Volume Down kill switch.

---

## 2. Hero Video Script (30 Seconds — Record First!)

*Setup*: Mount a phone on a clean desk at a slight angle with a second camera (or clean screen recording + inset hand cam so viewers see your real finger tap and voice!).

| Timestamp | Action on Phone | On-Screen Caption |
|---|---|---|
| `0:00–0:04` | Tap floating pill MIC, say: *"Open YouTube and search lo-fi beats"* | **Just say it. Powered by local Ollama.** |
| `0:04–0:12` | Pill waveform animates → YouTube launches → types query → results load | **Sees your screen. Acts across any app.** |
| `0:12–0:17` | Say: *"Scroll down"* → instant scroll → *"Show numbers"* → badges `1..24` appear | **Local commands run in <1 ms — zero cloud.** |
| `0:17–0:25` | Tap a *"Pay now"* checkout demo → separate amber/red Approval modal pops up; user says *"Allow"* (ignored!), then taps **Allow** with finger | **Payments & deletes ALWAYS require your real finger tap.** |
| `0:25–0:30` | End card: Skyhand Night-Sky logo + `Apache-2.0 · Fast & Lightweight · Android 8+` + GitHub URL | **Any AI. Your phone. Your rules.** |

### 8 Required Screenshots (`fastlane/metadata/android/en-US/images/phoneScreenshots/`)
1. `01-home-starters.png` — Home screen showing *"Who hears you"*, waveform, and 3 One-Tap Starters
2. `02-floating-pill.png` — Floating Night-Sky Dynamic Island over another app
3. `03-numbered-buttons.png` — `"Show numbers"` overlay badges `1..28` on a real app
4. `04-approval-guard.png` — Separate Approval Window flagging a payment action (`Physical tap required`)
5. `05-ai-dropdown-ollama.png` — Your AI screen showing Provider Dropdown + Free Ollama Server card
6. `06-safety-switches.png` — Safety screen with native `SwitchCompat` rows & Privacy Shield
7. `07-shortcuts-memory.png` — Plain-English Shortcuts & private on-device Memory
8. `08-multilingual-hindi-spanish.png` — Split collage showing Hindi & Spanish UI localization

---

## 3. Ready-to-Post Community Launch Copy

### A. `r/LocalLLaMA` & `r/selfhosted` (Week 1 — Strongest Initial Audience)
**Title**: `I built Skyhand: a fast, lightweight open-source Android agent that lets your local Ollama vision model operate your phone (with physical-tap payment guards)`

**Body**:
> Hey r/LocalLLaMA! Most "AI phone agents" either lock you into one cloud vendor, require a PC tethered over ADB running Python scripts, or try to cram a multi-GB model onto your phone until it throttles.
>
> **Skyhand** (`io.skyhand.android`, Apache-2.0 licensed) is a standalone, lightweight native Kotlin Android app (Android 8.0–15, R8-optimized with ArtProfile) that connects directly to your self-hosted **Ollama / LM Studio / vLLM** server over Tailscale HTTPS (or `adb reverse`)—plus 10 optional BYOK modes if you ever want cloud fallback.
>
> **What makes it practical for daily use:**
> - **<1 ms Offline Fast-Path**: Everyday commands (*"scroll down"*, *"open calculator"*, *"show numbers"*, *"set timer 5m"*, *"flashlight on"*) run 100% locally in pure Kotlin without waking up your GPU.
> - **Built-in Vision Probe**: Point it at your Ollama `/v1` URL and it automatically tests candidate vision models (`qwen2.5vl`, `gemma3`, etc.) with a tiny 64×32 color probe—never your real screen.
> - **Real Safety Brakes**: Separate WindowManager approval surface for pay/send/delete (voice `"Allow"` is blocked for payments/deletes—finger tap required), automatic **Privacy Shield** that pauses capture on lock screens, password managers, 2FA, and banking apps, plus double-press Volume Down emergency stop.
>
> [30s Demo Video] · GitHub + Signed APK: `https://github.com/srishiva21/skyhand`
> *(Credits: Ported portions derive from Saad Kamal's desktop Opensky project under MIT.)*
>
> Would love feedback on which local vision-tool models (`qwen2.5vl:7b`, `llama/gemma` variants) work best on your setups!

---

### B. Hacker News (`Show HN` — Week 2 Main Launch)
**Title**: `Show HN: Skyhand – Fast, lightweight open-source Android AI agent with tap-to-approve safety`

**First Comment**:
> Hi HN! Skyhand is an Apache-2.0 Android app (R8 + ArtProfile optimized, `minSdk 26`, no bundled LLM bloat) that operates Android apps via Accessibility + in-memory MediaProjection, using either your own local Ollama/vLLM server or your own API key (Gemini Live, OpenAI Realtime, OpenRouter, DeepSeek, Vercel).
>
> Three engineering choices we cared most about:
> 1. **No bundled LLMs or Compose bloat**: Pure Android Views + 6 dependencies keep cold start fast on 2018 2GB-RAM phones, while a `<1 ms` local parser handles common navigation/power-tools offline.
> 2. **Treating screen content as hostile**: Because indirect prompt injection on web pages is unsolved, risky actions (`pay`, `delete`, `run`, blind coordinate taps) are intercepted by an `ActionGuard` and rendered on a separate `WindowManager` approval surface with a 400ms click-jacking guard, hidden Unicode (`<U+200B>`, `<U+202E>`) revelation, 24s fail-closed timeout, and physical finger-tap enforcement (verified against a 25-case injection test corpus in CI).
> 3. **Privacy Shield**: Automatically drops frames and mutes outbound audio when the phone is locked or foregrounds password managers, 2FA authenticators, or banking apps.
>
> Architecture & threat model docs are in `/docs`. Happy to answer any questions about Android Accessibility quirks, GPU `ImageReader` row-stride bugs, or prompt-injection edge cases!

---

### C. Product Hunt (Week 2)
- **Tagline** (60 chars): `Fast, lightweight open-source AI agent for Android`
- **First Maker Comment**: Highlight *Bring your own key or free local Ollama*, *<1 ms offline commands*, *Tap-to-approve safety*, and *5 UI languages (EN, HI, ES, PT-BR, ID)*.

---

### D. X / Bluesky / LinkedIn Post (Attach 30s Video)
> Meet **Skyhand** — a fast, lightweight open-source AI agent for Android.
>
> ⚡ `<1 ms` offline commands (scroll, number buttons, alarms, torch)
> 🏠 Connect free local Ollama or any cloud AI key (Keystore encrypted)
> 🛡 Refuses to pay or delete without your physical finger tap
> 📱 Runs on any Android 8+ phone
>
> GitHub + APK: https://github.com/srishiva21/skyhand

---

### E. IzzyOnDroid Inclusion Request Template
Open an issue at `https://gitlab.com/IzzyOnDroid/repo/-/issues` with:
- **App ID**: `io.skyhand.android`
- **Repo URL**: `https://github.com/srishiva21/skyhand`
- **License**: Apache-2.0 (upstream Opensky MIT notice preserved in `NOTICE.md`; signed APK attached to GitHub Releases; Fastlane metadata included in `fastlane/metadata/android/en-US/`).
- **Note**: Optional BYOK cloud AI endpoints (`NonFreeNet`), with full offline mode & self-hosted Ollama support.

---

## 4. Launch KPI Tracker (First 30 Days — Zero Telemetry)

| Metric | 30-Day Target | Where to Check |
|---|---|---|
| GitHub Stars | `500+` | GitHub repo insights |
| Release APK Downloads | `2,000+` | GitHub Releases API (`assets[].download_count`) |
| Community Issues / Discussions | `50+` | GitHub Issues & Discussions |
| External Pull Requests | `5+` | GitHub PRs (`good first issue` labels) |
| 5-User Usability SUS Score | `>= 75` (`< 3 min` to first command) | [qa-device-checklist.md](../qa-device-checklist.md) |
