package io.opensky.android.design

/**
 * Offline in-app open-source attributions, privacy summary, and safety disclaimer.
 */
object OpenSourceLicenses {
    val SUMMARY_TEXT: String = """
        Skyhand for Android (Apache License 2.0)
        Copyright 2026 srishiva21 and Skyhand Contributors

        Upstream Attribution (MIT License):
        Ported portions and the 64×32 vision-probe test image derive from Opensky.
        Copyright (c) 2026 Saad Kamal and Opensky contributors (MIT License).

        Open-Source Runtime Libraries (Apache License 2.0):
        • AndroidX Core, AppCompat & Lifecycle — The Android Open Source Project
        • Material Components for Android — Google LLC
        • Kotlin Standard Library & Coroutines — JetBrains s.r.o.
        • OkHttp & Okio — Square, Inc.

        Full Apache-2.0 text: https://www.apache.org/licenses/LICENSE-2.0
    """.trimIndent()

    val PRIVACY_AND_DISCLAIMER: String = """
        Privacy Summary:
        • Zero accounts, zero Skyhand servers, zero analytics or telemetry.
        • API keys are encrypted in Android Keystore (AES-256-GCM) with cloud backup disabled.
        • Local commands, Shortcuts, and Memory stay 100% on your phone.
        • Screen frames and prompts are sent ONLY to the AI provider or self-hosted server you configure, and pause automatically on lock screens, password managers, and banking apps when Privacy Shield is on.

        Safety Disclaimer:
        AI models can make mistakes and untrusted screen content can contain misleading instructions. Always review approval prompts before tapping Allow. Double-press Volume Down or tap ■ anytime to stop immediately.
    """.trimIndent()
}
