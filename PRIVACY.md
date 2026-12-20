# Skyhand Privacy Policy

*Last updated: 2026-12-20*

Skyhand is an open-source, self-custodied Android app. **Skyhand operates zero servers, requires no user account, and collects zero analytics, telemetry, crash reports, or advertising identifiers.**

---

## 1. Data That Never Leaves Your Phone

- **API Keys & Server Credentials**: Encrypted on-device using hardware-backed **Android Keystore AES-256-GCM**. Cloud backups and device-transfer extraction are disabled (`android:allowBackup="false"`).
- **Local Commands & Shortcuts**: Built-in commands (*scroll, open app, go back, media controls, show numbers, alarms, timers, flashlight, dialer*) and saved Shortcuts run 100% locally on your phone with zero network requests.
- **Memory (Notes & Imported Files)**: Stored exclusively in a local SQLite database inside Skyhand's private app storage. Only short matching snippets are attached when you explicitly ask an AI provider a question that matches your notes.
- **On-Device Voice Mode**: When using non-Live providers (or Local Commands Only), speech-to-text uses Android's system/on-device `SpeechRecognizer` and offline `TextToSpeech`—Skyhand never uploads raw audio to your AI provider.
- **Diagnostics Log**: Stored solely in volatile RAM (ring buffer of up to 30 sanitized status lines) and wiped when the app closes unless you tap *Copy diagnostics* yourself.

---

## 2. Data Sent Only to the AI Provider You Configure

Nothing is sent anywhere until you connect an AI provider and issue a command:

| Mode You Choose | What Is Sent to Your Chosen Provider | Who Receives It |
|---|---|---|
| **Offline / Local Commands Only** | **Nothing** (0 network requests) | Nobody |
| **Self-Hosted Server (Ollama / LM Studio / vLLM)** | Your prompt + current screenshot (if Screen Vision is on) + optional button names (off by default) | Only your own server (`https://` or `http://127.0.0.1`) |
| **Standard Cloud AI** (Gemini, OpenAI, OpenRouter, Vercel, DeepSeek, TrustedRouter) | Your text transcript + current screenshot (if Screen Vision is on) + optional sanitized button names (off by default). OpenAI Responses requests set `store: false`. | Only the provider whose API key you entered |
| **Live Voice AI** (Gemini Live, OpenAI Realtime, OpenRouter Live) | Live microphone audio chunks + periodic screen frames while unmuted and active | Only the Live provider whose API key you entered |

---

## 3. Built-In Privacy Protections

- **Privacy Shield (On by Default)**: Automatically pauses screen capture and live audio streaming whenever your phone is on the lock screen or inside password managers, 2FA authenticators, or banking/payment apps.
- **Password Field Exclusion**: Nodes marked `isPassword` by Android Accessibility are stripped before any UI control list is built.
- **Button Names Private by Default**: Sharing sanitized UI button names with an AI provider is **off by default** and automatically resets to **off** whenever you switch AI providers.
- **Strict HTTPS Transport**: Unencrypted `http://` traffic is blocked by Android Network Security Config and OkHttp except to `localhost` / `127.0.0.1`.

---

## 4. How to Inspect or Delete All Data

- **Delete API Keys**: Open **Your AI** and switch to *Offline Commands Only* or clear Android App Storage.
- **Delete Memory & Shortcuts**: Open **Memory** → *Clear all memory* and delete any saved Shortcuts.
- **Revoke Permissions Anytime**: Turn off Accessibility, Display Over Other Apps, Microphone, or Screen Vision in Android Settings, or uninstall Skyhand to erase all app-private files and Keystore entries immediately.

---

## 5. Safety Disclaimer

AI models can misread screens or make mistakes, and untrusted web pages or messages may attempt prompt injection. Always review approval prompts carefully before tapping **Allow** on payments, messages, deletions, or installs. You can stop Skyhand instantly at any time by tapping **■**, touching the screen during an action, or **double-pressing Volume Down**.
