# Android 13–15 & OEM Troubleshooting Guide

Different Android phone makers add extra permission toggles for Accessibility and background services. Find your phone below:

---

## 1. Android 13, 14 & 15: "Restricted setting" on Accessibility

When you install an APK outside Google Play (GitHub, Obtainium, F-Droid, IzzyOnDroid), Android disables the Accessibility switch until you unlock restricted settings once:

1. Tap the greyed-out **Skyhand** entry in Android Accessibility settings once (so Android registers that you tried).
2. Return to **Skyhand → Safety** and tap **🔓 Open App Info → ⋮ → Allow restricted settings**.
3. Tap the **⋮** menu in the top-right corner of App Info (on some phones, scroll to the bottom of App Info) and tap **Allow restricted settings**.
4. Authenticate with your fingerprint/PIN, then go back to **Accessibility** and turn **Skyhand** ON.

---

## 2. Samsung (One UI 6 / 7)

- **Prevent background sleep**: Open **Settings → Apps → Skyhand → Battery** → choose **Unrestricted**.
- Also check **Settings → Battery → Background usage limits → Never auto sleeping apps** and add **Skyhand**.

---

## 3. Xiaomi / Redmi / POCO (MIUI & HyperOS)

- **Autostart**: Open **Settings → Apps → Manage apps → Skyhand** → turn **Autostart** ON.
- **Battery saver**: Tap **Battery saver** → select **No restrictions**.
- **Display pop-up windows**: Under **Other permissions**, enable **Display pop-up windows while running in the background**.

---

## 4. OnePlus / OPPO / Realme / Vivo

- Open **Settings → Apps → App management → Skyhand → Battery usage**:
  - Enable **Allow background activity** (and **Allow auto launch**).
- Lock Skyhand in Recents (open Recent Apps → tap `⋮` on Skyhand → **Lock**) if your ROM aggressively clears foreground overlays during heavy gaming.

For additional model-specific guides, see [dontkillmyapp.com](https://dontkillmyapp.com).
