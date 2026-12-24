# AGENTS.md — LTPO 165 Developer & Agent Handoff Runbook

Read [INTENT.md](INTENT.md) first for user intent, hardware/kernel proof, banking safety research, and non-negotiable invariants.

---

## 1. Environment & Fast Build Loop (Works on Phone Termux AND Linux CI)

This project uses a **zero-Gradle, zero-dependency** native Android build (`aapt2` + `javac` + `d8.jar` + `apksigner.jar`) so it compiles and signs in **~3 seconds** directly on the OnePlus 15 inside Termux ARM64 *and* identically on GitHub Actions `ubuntu-latest`.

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
- Signing key matches the installed build, so `adb install -r` preserves SharedPreferences and permissions seamlessly.

### Signing Key Setup (Shared Across Local CLI Tools & GitHub Actions)
- **Local persistent keystore:** `~/.ltpo165/ltpo165.keystore`
  - `build.sh` lookup order: `$LTPO165_KEYSTORE` → `~/.ltpo165/ltpo165.keystore` → `./debug.keystore`.
  - Default alias: `ltpo165`, default password: `android` (overridable via `LTPO165_KEYSTORE_PASS`, `LTPO165_KEY_ALIAS`, `LTPO165_KEY_PASS`).
  - **NEVER commit any `*.keystore` or `*.jks` file to git** (blocked in `.gitignore`).
- **GitHub Actions CI Secrets:** `KEYSTORE_BASE64`, `KEYSTORE_PASS`, `KEY_ALIAS`, `KEY_PASS`.
  - Every push to `main` builds & uploads a signed APK artifact; pushing tag `vX.Y.Z` publishes a signed GitHub Release after checking the tag and signing certificate.

### Termux ARM64 Toolchain Notes
- `aapt2`: native ARM64 `/data/data/com.termux/files/usr/bin/aapt2` (SDK's `aapt2` is x86_64).
- `d8` & `apksigner`: invoked via `java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8` and `java -jar "$BT/lib/apksigner.jar"`.
- `zipalign`: Python 4-byte `resources.arsc` aligner embedded in `build.sh`.
- Java: OpenJDK 21 compiling with `--release 11` against `$ANDROID_HOME/platforms/android-36/android.jar`.

---

## 2. Architecture Map (v2.5.0)

### Core Engine (Zero Accessibility, Zero Overlay Required, Zero Choreographer)
| File | Responsibility |
|---|---|
| `src/com/ltpo165/app/LtpoEngineService.java` | Foreground `specialUse` service running a single `THREAD_PRIORITY_DEFAULT` `HandlerThread` state machine. Combines ColorOS VRR (`OplusVrrBridge`), optional Precision input timing (`PowerActivityProbe`), GPU motion (`OplusOifaceBridge`), incremental `UsageStats`, conditional `ContentObserver` brightness tracking, immutable `Config` snapshots, `pendingRelease` retries, and `stopSelf()` when Master is OFF. |
| `src/com/ltpo165/app/OplusRateBridge.java` | Cached binder bridge to `oplusscreenmode` (tx 16 and tx 13). `DisplayVote.java` keeps each token on its original route until release is confirmed. |
| `src/com/ltpo165/app/OplusVrrBridge.java` | Zero-permission bridge to `oplus_vrr_service` (`tx 69` `getRefreshRateInfo()` → `<reason>_<renderHz>_<modeHz>`) with zero-allocation inline ASCII float parser and cooldown circuit-breaker. |
| `src/com/ltpo165/app/OplusOifaceBridge.java` | Zero-permission bridge to `oplusoiface` (`tx 863` `getGpuLoad()`) with cooldown circuit-breaker. |
| `src/com/ltpo165/app/PowerActivityProbe.java` | Zero-String-allocation raw-byte scanner over `IBinder.dumpAsync("power")` + `Os.poll` (600 ms read timeout, zero helper threads) reading `mLastUserActivityTime(excludingAttention)` when one-time `DUMP` is granted. |
| `src/com/ltpo165/app/Prefs.java` | SharedPreferences wrapper + O(1) banking/UPI payment app exclusion set (GPay, PhonePe, Paytm, Axis, HDFC, SBI, ICICI, Kotak, etc.) + camera detection. |
| `src/com/ltpo165/app/BootReceiver.java` | Auto-starts engine on `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED` when enabled. |
| `src/com/ltpo165/app/LtpoTileService.java` | Quick Settings tile with instant 1-tap ON/OFF toggle and FGS failure safety. |

### Optional battery monitor

- `MonitorActivity` owns the two independent switches, display filters, export and history deletion. `MonitorService` is an opt-in foreground service within the same APK. It does not start the engine. Preserve monitoring during stock periods.
- `MonitorStats` contains interval validation and frame arithmetic. `MonitorStore` handles private SQLite writes, comparisons, retention and CSV on a single worker. Never backfill missed service time or mix stock, 144 and 165 Hz.
- No alarms, wake locks or screen-off timer. `MotionActivity` observes only its own window while visible and recording. Keep the engine work limited to existing transitions.
- `SurfaceTestActivity` shows known still backgrounds while visible. Keep the warm-up and trials out of everyday totals. Database schema 2 preserves v1 rows with unknown context. Match both SQL queries when changing the filters.
- `bash test.sh` runs engine, monitor and selection animation assertions. For a smoke test, check recording with the master off, manual mode switches, plug/unplug, lock/unlock, process restart, CSV export and clear. See [evaluation.md](docs/evaluation.md).

### UI Layer (Codex `ui/refresh` Native Redesign — Dark, Light & System Themes)
| File | Responsibility |
|---|---|
| `src/com/ltpo165/app/Ui.java` | Base Activity: edge-to-edge `WindowInsets`, custom animated `Toggle`, `Choices` segmented control, ripple cards, theme recreation. |
| `src/com/ltpo165/app/Appearance.java` | Dark / Light / System color tokens shared by Activities and the optional floating pill. |
| `src/com/ltpo165/app/Ribbon.java` | Folded dial artwork. Geometry is built on resize and transformed during peak selection by `SelectionMotion`. |
| `src/com/ltpo165/app/Controller.java` | Clean UI ↔ `LtpoEngineService` facade using multi-listener `addListener`/`removeListener`. |
| `src/com/ltpo165/app/MainActivity.java` | Hero dashboard, Peak rate, Idle delay, App rules link, optional Floating indicator (requires Overlay + Usage Access), Low light guard, Motion test link. |
| `src/com/ltpo165/app/AppsActivity.java` | Scope selector (`All apps` / `Selected only`), app list count, Hold peak in games, Skip camera. |
| `src/com/ltpo165/app/PickerActivity.java` | Searchable app list with async cached app icons (`LruCache`), select/clear tools. |
| `src/com/ltpo165/app/SettingsActivity.java` | Dark/Light/System selector, Usage access, Quick Settings tile installer, live controller stats, optional Precision mode ADB instructions. |
| `src/com/ltpo165/app/MotionActivity.java` | Smooth scrollable scale for feeling 165 Hz ↔ idle transitions. |

### ColorOS 17 Vendor `rateId` Table (OnePlus 15 `CPH2745`)
`0`=release/auto, `1`=90 Hz, `2`=60 Hz, `3`=120 Hz (1–120 Hz LTPO), `4`=144 Hz, `7`=165 Hz, `8`=185 Hz (OP16).

---

## 3. Live Verification Commands (via ADB)

Check real Qualcomm HWC ADFR min-FPS drops (`165 → 33 → 120 → 1`):
```bash
ADB="adb -s 127.0.0.1:35559"
$ADB shell "logcat -b all -d | grep -E 'LTPO165|oplus-adfr2minfps: calculateMinfps|setAdfr2minfpsQsyncMode' | tail -n 40"
```
Check active SurfaceFlinger mode, `oplusscreenmode` votes, and `oplus_vrr_service` `tx 69`:
```bash
$ADB shell "dumpsys SurfaceFlinger | grep -E 'activeMode=|renderRate=' | head -n 4"
$ADB shell "dumpsys oplusscreenmode | grep -E 'mCurrentPickRate=|PRIORITY_' | head -n 8"
$ADB shell "service call oplus_vrr_service 69"
```

---

## 4. Strict Invariants (Do NOT Break!)

1. **NEVER declare or enable an `AccessibilityService`:** Sideloaded AccessibilityServices trigger Google Pay India's server-side reboot-latched payment block (`UNKNOWN_CONTROLLING`/`CAPTURING`).
2. **NEVER require `SYSTEM_ALERT_WINDOW` for the core engine:** Running a sideloaded app with granted overlay emits `UNKNOWN_OVERLAYS` in Play Integrity. Floating pill MUST remain opt-in, OFF by default, and gated on Usage Access so it auto-hides over banking/UPI apps.
3. **NEVER use a background `Choreographer.FrameCallback` loop on ColorOS 17:** ColorOS 17 delivers synthetic 120/165 Hz VSync even on static 1 Hz screens, wasting ~500k wakeups/hr without distinguishing stillness.
4. **Zero wakeups when idle/off:** Screen OFF → 0 wakeups; Master OFF → release token + `stopSelf()`; `DIM_GUARD` (no pill) → `return 0L` until `brightnessObserver` crosses threshold.
5. **Always release `displayToken` safely:** Guard `hold`/`release` with `rateLock` + `destroyed` flag, join `engineThread` in `onDestroy()`, and retry on IPC error (`pendingRelease`).
6. **ColorOS brightness is `0..4095`:** Always scale against `config_screenBrightnessSettingMaximum` with dynamic ceiling expansion.
