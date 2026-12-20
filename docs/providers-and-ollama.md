# Connecting AI Providers & Free Local Ollama

Skyhand supports **11 AI modes**—from zero-cost local Ollama servers to full-duplex live voice models.

---

## Option 1: Free & 100% Private with Ollama / LM Studio / vLLM

Because Android blocks unencrypted `http://` traffic over Wi-Fi for your security, connect your phone to your PC/server using either **USB (`adb reverse`)** or **HTTPS (Tailscale / Caddy)**:

### Method A: Over Wi-Fi with Tailscale HTTPS (Recommended, Zero Port-Forwarding)
1. Install [Tailscale](https://tailscale.com) on your computer and Android phone.
2. Pull a vision+tool capable model in Ollama on your computer:
   ```bash
   ollama pull qwen2.5vl:7b
   ```
3. Expose Ollama over Tailscale HTTPS on your computer:
   ```bash
   tailscale serve --bg 11434
   ```
4. Copy the `https://<your-machine>.<tailnet>.ts.net` URL shown by Tailscale, append `/v1`, and paste it into Skyhand → **Your AI → Free & private server**:
   `https://my-pc.tail1234.ts.net/v1`
5. Tap **Test vision & connect server**.

### Method B: Over USB Cable (`adb reverse`, Zero Certs Needed)
1. Connect your phone via USB with USB Debugging enabled and run:
   ```bash
   adb reverse tcp:11434 tcp:11434
   ```
2. In Skyhand → **Your AI → Free & private server**, enter:
   `http://127.0.0.1:11434/v1`
3. Tap **Test vision & connect server**.

---

## Option 2: Cloud API Keys (Auto-Recognized)

Paste any key into **Your AI → Use an API key**:

| Provider | Key Prefix | Modes Available | Live Model Browser |
|---|---|---|---|
| **Google Gemini** | `AIza...` | Gemini Live (full-duplex audio) & Gemini HTTP | Default + custom ID |
| **OpenAI** | `sk-proj-...` / `sk-...` | Responses API (`store=false`) & OpenAI Realtime | Default + custom ID |
| **OpenRouter** | `sk-or-v1-...` | Standard Vision+Tools & OpenRouter Live Audio | ✅ Yes (live catalog) |
| **Vercel AI Gateway** | `vck_...` | Standard Vision+Tools | ✅ Yes (live catalog) |
| **DeepSeek** | `sk-...` | DeepSeek (`thinking=disabled` for low latency) | ✅ Yes (live catalog) |
| **TrustedRouter** | `sk-tr-...` | Standard Vision+Tools | ✅ Yes (live catalog) |

All keys are verified with a lightweight read check before saving and encrypted inside **Android Keystore AES-256-GCM**.
