# Building Skyhand From Source

This guide walks through building, testing, signing, and installing **Skyhand for Android** (`io.skyhand.android`) from scratch on **Windows**, **macOS**, and **Linux** — including how to run it on an **Android Emulator** if you do not have a physical phone.

> **Just want to install the app (no coding)?**
> Grab the prebuilt APK from **[GitHub Releases](https://github.com/srishiva21/skyhand/releases/latest)**. Works directly in a mobile browser or the GitHub mobile app.

---

## 1. Exact Requirements

| Tool | Version Used by This Repo | Notes |
|---|---|---|
| **Git** | Any modern version | To clone the repository |
| **JDK** | **JDK 17** | Required by Kotlin `2.0.21` / AGP `8.7.3` (do not use JDK 8, 11, or 23+ for Gradle) |
| **Android SDK** | **Compile SDK 35** (`platforms;android-35`) + Build-Tools `35.0.0` (or latest) | Installed automatically via Android Studio or `sdkmanager` |
| **Gradle** | **8.10.2** (automatic via `./gradlew` wrapper) | Do **not** install Gradle globally |
| **RAM / Disk** | 8 GB RAM recommended (`-Xmx3g`), ~4 GB free disk | For Android SDK + Gradle cache |

**Project target details:** `minSdk = 26` (Android 8.0), `targetSdk = 35` (Android 15), `applicationId = "io.skyhand.android"`, `versionName = "1.2.0"`.

---

## 2. Method A — Android Studio (Easiest, GUI)

Best if you are new to Android builds or want to test on an **emulator** (no physical phone needed).

1. **Install Android Studio** (includes JDK 17 and Android SDK manager): https://developer.android.com/studio
2. Open Android Studio → **Get from VCS** → paste:
   ```text
   https://github.com/srishiva21/skyhand.git
   ```
   *(Or clone manually and choose **Open** → select the `skyhand` folder.)*
3. When prompted, accept the SDK license and let **Android Studio install SDK Platform 35**.
4. Wait for **Gradle Sync** at the bottom bar to finish cleanly (`local.properties` is created automatically and is gitignored).
5. **To build an installable APK:**
   - Top menu: **Build → Build Bundle(s) / APK(s) → Build APK(s)**.
   - When finished, click **locate** in the notification — your APK is at:
     ```text
     app/build/outputs/apk/debug/app-debug.apk
     ```
6. **To run without a physical phone (Emulator):**
   - Open **Tools → Device Manager → Create device**.
   - Pick **Pixel 7** (or any phone profile) → choose **API 34 or 35** system image → **Finish**.
   - Select the emulator in the top toolbar and click **Run ▶**.

---

## 3. Method B — Windows (PowerShell, Command Line)

### Step 1: Clone the repository
```powershell
git clone https://github.com/srishiva21/skyhand.git
cd skyhand
```

### Step 2: Check JDK 17 & Android SDK
```powershell
java -version
```
Make sure it reports **17.x**. If not, install Eclipse Temurin 17 (e.g., `winget install EclipseAdoptium.Temurin.17.JDK`) and point `JAVA_HOME` at it for this terminal:
```powershell
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-17.0.x-hotspot"
```

### Step 3: Tell Gradle where your Android SDK lives
*(Skip if `ANDROID_HOME` is already set or Android Studio already created `local.properties`.)*
Replace `YOUR_USER` with your Windows username (note the **double backslashes** `\\`):
```powershell
Set-Content -Path local.properties -Value "sdk.dir=C:\\Users\\YOUR_USER\\AppData\\Local\\Android\\Sdk"
```

### Step 4: Build the APKs
```powershell
# Installable Debug APK (ready to install right away)
.\gradlew.bat assembleDebug --no-daemon

# Fast, R8-optimized preview APK (v1/v2/v3 signed — installs directly & runs at full speed!)
.\gradlew.bat assemblePreview --no-daemon

# R8-optimized Release APK (enforces <= 15 MB bloat guard)
.\gradlew.bat verifyApkSizeBudget --no-daemon
```

### Output locations
| APK | Path | Size | Installable directly? |
|---|---|---|---|
| **Preview (Recommended)** | `app\build\outputs\apk\preview\app-preview.apk` | `~2.9 MB` | **Yes** (R8 + ArtProfile + v1/v2/v3 signed — full speed!) |
| **Debug** | `app\build\outputs\apk\debug\app-debug.apk` | `~7.5 MB` | **Yes** (debug-signed, slower runtime) |
| **Release (unsigned)** | `app\build\outputs\apk\release\app-release-unsigned.apk` | `~2.4 MB` | **No** — sign it in Section 6 first (unsigned APKs fail to parse!) |

---

## 4. Method C — macOS / Linux (Terminal)

```bash
git clone https://github.com/srishiva21/skyhand.git
cd skyhand
chmod +x gradlew

# Confirm JDK 17
java -version

# Point Gradle at your Android SDK (if ANDROID_HOME is not set)
# macOS default:
echo "sdk.dir=$HOME/Library/Android/sdk" > local.properties
# Linux default:
# echo "sdk.dir=$HOME/Android/Sdk" > local.properties

# Build installable fast Preview APK & R8 Release APK
./gradlew assemblePreview assembleDebug verifyApkSizeBudget --no-daemon
```

Outputs are at:
- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/release/app-release-unsigned.apk`

---

## 5. Run Tests & All Quality Gates

Every PR and release runs these exact checks:

**Windows (PowerShell):**
```powershell
.\gradlew.bat verifyFileLineBudget detekt testDebugUnitTest koverVerify lintDebug verifyApkSizeBudget --no-daemon
```

**macOS / Linux:**
```bash
./gradlew verifyFileLineBudget detekt testDebugUnitTest koverVerify lintDebug verifyApkSizeBudget --no-daemon
```

What each gate checks:
- `verifyFileLineBudget` — every production `.kt` file is `<= 400` lines.
- `detekt` — static code analysis with zero issues.
- `testDebugUnitTest` — unit tests, 25-case prompt-injection corpus, and Robolectric UI tests.
- `koverVerify` — line coverage `>= 60%` on core/safety/provider/command/RAG/design packages.
- `lintDebug` — strict Android Lint (`abortOnError = true`).
- `verifyApkSizeBudget` — builds the R8-optimized release APK and fails if it exceeds `15 MB` (prevents accidental bloat without restricting crisp assets or speed optimizations).

---

## 6. Build a Signed Release APK

Android refuses to install `app-release-unsigned.apk` directly. To produce a **signed** release APK you can share or publish:

### Step 1: Generate a keystore **outside** the repo (one time)
Back this file and passwords up somewhere safe — Android requires the **exact same key** for every future app update! **Never commit `.jks` or `.keystore` files to Git.**

**Windows (PowerShell):**
```powershell
keytool -genkeypair -v -keystore "$HOME\skyhand-release.jks" -keyalg RSA -keysize 2048 -validity 10000 -alias skyhand
```

**macOS / Linux:**
```bash
keytool -genkeypair -v -keystore "$HOME/skyhand-release.jks" -keyalg RSA -keysize 2048 -validity 10000 -alias skyhand
```

### Step 2: Set the 4 signing env vars & build
**Windows (PowerShell):**
```powershell
$env:OPENSKY_KEYSTORE_PATH     = "$HOME\skyhand-release.jks"
$env:OPENSKY_KEYSTORE_PASSWORD = "YOUR_STORE_PASSWORD"
$env:OPENSKY_KEY_ALIAS         = "skyhand"
$env:OPENSKY_KEY_PASSWORD      = "YOUR_KEY_PASSWORD"

.\gradlew.bat assembleRelease verifyApkSizeBudget --no-daemon
```

**macOS / Linux:**
```bash
export OPENSKY_KEYSTORE_PATH="$HOME/skyhand-release.jks"
export OPENSKY_KEYSTORE_PASSWORD="YOUR_STORE_PASSWORD"
export OPENSKY_KEY_ALIAS="skyhand"
export OPENSKY_KEY_PASSWORD="YOUR_KEY_PASSWORD"

./gradlew assembleRelease verifyApkSizeBudget --no-daemon
```

Result: **`app/build/outputs/apk/release/app-release.apk`** (v1/v2/v3 signed, R8-optimized with ArtProfile).

### Step 3: Print its SHA-256 checksum
```powershell
# Windows PowerShell
Get-FileHash app\build\outputs\apk\release\app-release.apk -Algorithm SHA256
```
```bash
# macOS / Linux
sha256sum app/build/outputs/apk/release/app-release.apk
```

---

## 7. Install & Test on a Phone (or Without One)

### Option 1: USB + ADB (Fastest for testing)
1. On your phone: **Settings → About phone** → tap **Build number** 7 times.
2. **Settings → Developer options → USB debugging** → turn **ON**.
3. Plug into your computer and run:
   ```bash
   adb devices
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```
   *(Replace with `app/build/outputs/apk/release/app-release.apk` for a signed release build.)*

### Option 2: Copy APK manually to phone
Copy `app-debug.apk` (or signed `app-release.apk`) onto your phone via USB/Drive/Telegram → tap it in **Files** → allow *"Install unknown apps"* when prompted.

### Option 3: No Android phone? Use an Emulator
Follow **Step 6 of Section 2** (Android Studio → Device Manager → Pixel 7 / API 34–35 → Run ▶). Offline commands, Setup Wizard, Safety settings, and Accessibility all work inside the emulator. *(Microphone input can be enabled in Emulator Settings → Microphone.)*

### Required Android 13–15 Sideload Step
On Android 13, 14, and 15, sideloaded APKs show *"Restricted setting"* on the Accessibility toggle:
1. Inside Skyhand, tap **Open App Info** (or go to **Settings → Apps → Skyhand**).
2. Tap **⋮** (top-right corner) → **Allow restricted settings**.
3. Return to **Settings → Accessibility → Skyhand** and turn it **ON**.

---

## 8. Publishing a GitHub Release (Maintainers)

> **Why don't I see a "Release" button in GitHub Desktop?**
> GitHub Desktop does not have a Releases feature. Use the **GitHub website** (or push a Git tag once CI secrets are configured).

### Option A — Manual Upload (60 seconds)
1. Open **`https://github.com/srishiva21/skyhand/releases/new`** in your browser.
2. **Choose a tag**: `v1.2.0` (create new tag on `main`).
3. **Release title**: `Skyhand v1.2.0`.
4. Copy the notes from [`docs/releases/v1.2.0.md`](docs/releases/v1.2.0.md).
5. Drag and drop your **`.apk`** file directly (not a `.zip`, so mobile users can tap and install immediately) plus **`SHA256SUMS.txt`**.
6. Click **Publish release** *(or check **Set as a pre-release** while testing)*.

### Option B — Automatic Signed Release via GitHub Actions
1. Base64-encode your keystore:
   ```powershell
   [Convert]::ToBase64String([IO.File]::ReadAllBytes("$HOME\skyhand-release.jks")) | Set-Clipboard
   ```
   ```bash
   base64 -w 0 "$HOME/skyhand-release.jks"
   ```
2. Add these 4 repository secrets under **GitHub → Settings → Secrets and variables → Actions**:
   - `OPENSKY_KEYSTORE_BASE64`
   - `OPENSKY_KEYSTORE_PASSWORD`
   - `OPENSKY_KEY_ALIAS`
   - `OPENSKY_KEY_PASSWORD`
3. Push tag `v1.2.0`:
   ```bash
   git tag v1.2.0
   git push origin v1.2.0
   ```
   [`.github/workflows/release.yml`](.github/workflows/release.yml) automatically runs all tests/checks, builds and signs `Skyhand-v1.2.0-android.apk`, creates `SHA256SUMS`, attests provenance, and publishes the GitHub Release. *(Do not push a `v*` tag before adding the 4 secrets, or the workflow will fail.)*

---

## 9. Troubleshooting Common Build Errors

| Error | Fix |
|---|---|
| `SDK location not found` | Create `local.properties` with `sdk.dir=...` (see Sections 3–4) or open the project once in Android Studio. |
| `Unsupported class file major version` / Java error | Switch `JAVA_HOME` to **JDK 17** and re-run with `--no-daemon`. |
| `Permission denied: ./gradlew` (macOS/Linux) | Run `chmod +x gradlew` once. |
| `INSTALL_PARSE_FAILED_NO_CERTIFICATES` | You tried to install `app-release-unsigned.apk`. Install `app-debug.apk` or sign the release APK (Section 6). |
| `INSTALL_FAILED_UPDATE_INCOMPATIBLE` | A build signed with a different key (debug vs release) is already installed. Uninstall Skyhand first, then reinstall. |
| `Restricted setting` on Accessibility toggle | Open **Settings → Apps → Skyhand → ⋮ → Allow restricted settings** (Section 7). |
| Gradle runs out of memory | Close heavy apps or set `org.gradle.jvmargs=-Xmx2g` in `gradle.properties`. |
| `verifyApkSizeBudget` fails | Inspect what grew using `Build → Analyze APK` in Android Studio; guard limit is `15 MB` to prevent accidental bloat. |
