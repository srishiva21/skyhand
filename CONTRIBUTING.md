# Contributing to Skyhand

Thank you for helping keep Skyhand fast, accessible, lightweight, and safe on every Android 8.0+ phone!

## Engineering Guardrails (CI-Enforced)

1. **Every production Kotlin file `<= 400 lines`** (`./gradlew verifyFileLineBudget`). Split collaborators cleanly via hexagonal ports (`core/Ports.kt`).
2. **Release APK `<= 15 MB` bloat guard** (`./gradlew verifyApkSizeBudget`). We prioritize runtime speed and crisp assets over chasing an arbitrary 2 MB cap, while still avoiding heavy UI frameworks, reflection-heavy DI containers, or bundled ML models.
3. **Zero hardcoded UI strings**: Place user-visible strings in `app/src/main/res/values/strings.xml` (and update translations when possible).
4. **48dp accessibility minimum**: All interactive touch targets must set `minimumHeight >= dp(48)` and provide `contentDescription` on icon controls.
5. **Never weaken safety approvals**: Destructive actions (`pay`, `delete`, `run`, `unknown`, blind coordinate clicks) must always require a physical finger tap on `ApprovalOverlay`.
6. **Zero telemetry**: Never add analytics, ad SDKs, or remote crash trackers.

## Local Pre-PR Verification

```powershell
.\gradlew.bat verifyFileLineBudget detekt testDebugUnitTest koverVerify lintDebug assembleDebug verifyApkSizeBudget --no-daemon
```
