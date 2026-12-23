# AGENTS.md — LTPO 165 Developer & Agent Handoff Runbook

Read [INTENT.md](INTENT.md) first for user intent, hardware background, and non-negotiable invariants.

---

## 1. Environment & Fast Build Loop (Works on Phone Termux AND Linux CI)

This project deliberately uses a **zero-Gradle, zero-dependency** native Android build (`aapt2` + `javac` + `d8.jar` + `apksigner.jar`) so it compiles and signs in **~3 seconds** directly on the OnePlus 15 inside Termux ARM64 *and* identically on GitHub Actions `ubuntu-latest`.

### Build Locally (Termux ARM64 or Linux)
```bash
bash build.sh
```
Output: `build/LTPO165-v<versionName>.apk` (v3 APK-signed, 4-byte aligned `resources.arsc`).

### Install Over Existing App via Wireless ADB
```bash
ADB_DEV="$(adb devices | awk '/127\.0\.0\.1:.*device$/{print $1; exit}')"
adb -s "${ADB_DEV:-127.0.0.1:35559}" install -r build/LTPO165-*.apk
```
- Because the signing key matches the installed build, `adb install -r` preserves SharedPreferences and keeps `LtpoAccessibilityService` enabled and auto-reconnected!
- Also copy release builds to `/storage/emulated/0/Download/` if the user wants an easy backup APK.

### Signing Key Setup (CRITICAL — Shared Across Local CLI Tools & GitHub Actions)
- **Local persistent keystore:** `~/.ltpo165/ltpo165.keystore`
  - `build.sh` automatically checks `$LTPO165_KEYSTORE` → `~/.ltpo165/ltpo165.keystore` → `./debug.keystore`.
  - Default alias: `ltpo165`, default password: `android` (or overridden via `LTPO165_KEYSTORE_PASS`, `LTPO165_KEY_ALIAS`, `LTPO165_KEY_PASS`).
  - **NEVER commit any `*.keystore` or `*.jks` file to git** (blocked in `.gitignore`).
- **GitHub Actions CI Secrets:**
  - `KEYSTORE_BASE64` — base64 of `~/.ltpo165/ltpo165.keystore`
  - `KEYSTORE_PASS` — keystore password
  - `KEY_ALIAS` — key alias (`ltpo165`)
  - `KEY_PASS` — key password
- Every push to `main` runs `.github/workflows/build-apk.yml` and uploads a signed APK artifact. Pushing a tag `vX.Y.Z` automatically publishes a GitHub Release with the signed APK attached.

### Termux ARM64 Toolchain Quirks
- `aapt2`: uses native ARM64 `/data/data/com.termux/files/usr/bin/aapt2` (NOT `$ANDROID_HOME/build-tools/*/aapt2` which is x86_64).
- `d8` & `apksigner`: invoked directly via `java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8` and `java -jar "$BT/lib/apksigner.jar"` because Android SDK shell wrappers hardcode `#!/bin/bash`.
- `zipalign`: replaced with a 4-byte `resources.arsc` alignment pass in Python inside `build.sh` (Android SDK's `zipalign` binary is x86_64).
- Java: OpenJDK 21 compiling with `--release 11` against `$ANDROID_HOME/platforms/android-36/android.jar`.
- **Adding resources/XML layouts/drawables:** Anything placed in `res/` (XML layouts, vector drawables, colors, animations, styles) is automatically compiled by `aapt2 compile --dir res` and exposed via `com.ltpo165.app.R`. Note: `minSdkVersion=29`, `targetSdkVersion=36` (standard Android framework widgets & drawables only — no AndroidX/Material AAR dependencies unless you add a dependency fetcher).

---

## 2. Architecture Map

| File | Responsibility |
|---|---|
| `AndroidManifest.xml` | Package `com.ltpo165.app`, `MainActivity`, `LtpoAccessibilityService`, `LtpoTileService` |
| `src/com/ltpo165/app/OplusRateBridge.java` | Reflection + raw `IBinder.transact()` bridge to `oplusscreenmode` (`com.oplus.screenmode.IOplusScreenMode`). Uses tx `13` (`requestRefreshRateWithToken(boolean, int, IBinder)`) and exposes tx `12` (`requestGameRefreshRate(String, int)`). |
| `src/com/ltpo165/app/LtpoAccessibilityService.java` | Core state machine: 1×1 `(0,0)` `ACTION_OUTSIDE` touch sensor overlay, AccessibilityEvent scroll/window triggers, idle timer → token release, screen on/off receiver, game hold, camera skip, low-brightness guard (`0..4095` scale), zero-redraw floating status pill. |
| `src/com/ltpo165/app/LtpoTileService.java` | Quick Settings tile for 1-tap Master ON/OFF toggle from notification shade. |
| `src/com/ltpo165/app/MainActivity.java` | Current programmatic dark UI (target for UI/UX upgrade). Uses `WindowInsets` for Android 15–17 edge-to-edge compliance. |
| `src/com/ltpo165/app/Prefs.java` | `SharedPreferences` wrapper (`enabled`, `all_apps`, `peak_rate_id`, `idle_timeout_ms`, `show_pill`, `never_park_games`, `skip_camera`, `low_bright_guard`, `armed_apps`, `excluded_apps`). |
| `res/xml/accessibility_service_config.xml` | Event types (`typeViewScrolled|typeWindowStateChanged|typeViewClicked|typeViewLongClicked|typeTouchInteractionStart|typeGestureDetectionStart`). Intentionally excludes `typeWindowContentChanged` so blinking cursors / video players don't block 1 Hz idle! |

### ColorOS 17 Vendor `rateId` Table (OnePlus 15 `CPH2745`)
- `0` = release / stock auto
- `1` = 90 Hz
- `2` = 60 Hz
- `3` = 120 Hz (1–120 Hz LTPO domain)
- `4` = 144 Hz
- `7` = 165 Hz
- `8` = 185 Hz (OnePlus 16 only)

---

## 3. Live Verification Commands (via ADB)

Check app engine logs + real Qualcomm HWC ADFR min-FPS drops (`165 → 33 → 120 → 1`):
```bash
ADB="adb -s 127.0.0.1:35559"
$ADB shell "logcat -b all -d | grep -E 'LTPO165|oplus-adfr2minfps: calculateMinfps|setAdfr2minfpsQsyncMode' | tail -n 40"
```
Check active SurfaceFlinger mode & `oplusscreenmode` votes:
```bash
$ADB shell "dumpsys SurfaceFlinger | grep -E 'activeMode=|renderRate=' | head -n 4"
$ADB shell "dumpsys oplusscreenmode | grep -E 'mCurrentPickRate=|PRIORITY_|mOifaceRequestedRates=' | head -n 10"
```
Check panel brightness nits (remember: ColorOS stock histogram clamps dark gray below 50 nits!):
```bash
$ADB shell "settings get system screen_brightness; dumpsys oplus_vrr_service | grep -E 'brightness:|mNits:|CurrentModeId' | head -n 5"
```

---

## 4. Strict Invariants & Pitfalls (Do NOT Break!)

1. **Do NOT add `FLAG_NOT_TOUCHABLE` to `touchSensorView`:** Android's `InputDispatcher` skips `FLAG_NOT_TOUCHABLE` windows when delivering `ACTION_OUTSIDE`. Keep `1×1` at `(0, 0)` with `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL | FLAG_WATCH_OUTSIDE_TOUCH | FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS`.
2. **Do NOT subscribe to `typeWindowContentChanged`:** Blinking text cursors, clock ticks, and video playback fire it continuously and will prevent idle parking.
3. **Do NOT animate or periodically redraw `statusPillView`:** Only update it when `State` actually changes, otherwise SurfaceFlinger never idles to 1 Hz.
4. **Always call `OplusRateBridge.releaseDisplayRate(displayToken)` in `onDestroy()` and when Master Switch is turned OFF.**
5. **Respect Android 15–17 edge-to-edge:** Always apply `WindowInsets` padding on top/bottom containers in `MainActivity` (OnePlus 15 status bar cutout is `141px` ≈ `40dp`).
6. **ColorOS brightness is `0..4095`:** Never hardcode `0..255` comparisons for `Settings.System.SCREEN_BRIGHTNESS`; always scale against `config_screenBrightnessSettingMaximum` (`4095` on OnePlus 15).
