# Changelog

All notable changes to **Skyhand for Android** are documented in this file.
Format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and [Semantic Versioning](https://semver.org/).

## [1.2.0] - 2026-12-20

### Added
- **Rebrand & Legal Foundation**: Rebranded to **Skyhand** (`io.skyhand.android`) under **Apache-2.0** ([LICENSE](LICENSE)) with preserved upstream **MIT** attribution to Opensky ([NOTICE.md](NOTICE.md)), standalone [PRIVACY.md](PRIVACY.md), in-app Open-Source Licenses & Privacy dialogs, and Night-Sky SVG brand kit (`docs/brand/`).
- **Accessible, Plain-Language UX**:
  - Replaced `✅ / ○` toggle buttons with native `SwitchCompat` rows and replaced the 9-button provider list with a clean dropdown.
  - Added 3 One-Tap Starter Cards on Home, actionable **Fix now** permission banners, 3-card AI mode selector in Setup, plain-text multi-line **Shortcuts** + *"Save my last command as a shortcut"*, private **Memory**, and collapsible **Advanced & diagnostics** with local key-redacted diagnostics export.
  - Enforced `>= 48dp` touch targets, haptic feedback, TalkBack `contentDescription`s, first-run pill tip, and **5 full UI translations** (English, Hindi, Spanish, Brazilian Portuguese, Indonesian).
- **New-User 20-Task Safety Guard & 25-Case Prompt-Injection Corpus**: Prevents enabling *"Never ask"* before 20 tasks and verifies 25 adversarial injection/obfuscation payloads in CI.
- **Battery Optimization**: Automatic 3-minute idle `WakeLock` and low-latency `WifiLock` release with instant re-acquisition on voice/task activity.
- **Quality, Coverage & Release Gates**: Hexagonal ports (`UiController`, `ScreenSource`, `SystemLauncher`, `SpeechOutput`), CI `<= 400 LOC` file budget, Detekt static analysis, Robolectric UI tests, Kover `60%+` coverage gate, `<= 15 MB` APK bloat guard (fast-first R8 + ArtProfile), v1/v2/v3 APK signing, high-res multi-density launcher icons (`mdpi`–`xxxhdpi` + adaptive safe zone + crisp monochrome tile), fast `preview` build type, API 34 Emulator CI job, CodeQL security scanning, and GitHub Release build provenance attestation.
- **Docs, Distribution & Launch Kit**: Complete `docs/` site, GitHub Pages landing page, Fastlane & F-Droid metadata, 4-device QA matrix, and community launch kit.

## [1.1.0] - 2026-12-20
- Added speculative speech-onset screen prefetch, `SEE-6` overlay hide during turn captures, `copy_region` clipboard crop, silent MP4 `record`, double-press Volume Down kill switch, user-touch takeover, offline TTS, Quick Settings tile, Digital Assistant summon, Privacy Shield, live vision model browser, and R8 shrinking.
