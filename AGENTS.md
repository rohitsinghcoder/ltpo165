# AGENTS.md — LTPO 165 Developer & Agent Handoff Runbook

Read [INTENT.md](INTENT.md) first for user intent, hardware/kernel proof, banking safety research, and non-negotiable invariants. See [docs/evaluation.md](docs/evaluation.md) for the battery monitor methodology and [docs/research-and-optimizations.md](docs/research-and-optimizations.md) for deep OnePlus 15 / ColorOS 17 firmware findings, banking posture analysis, v2.5.3 optimizations, and on-device ADB diagnostic experiments.

---

## 1. Environment & Fast Build Loop (Works on Phone Termux AND Linux CI)

This project uses a **zero-Gradle, zero-dependency** native Android build (`aapt2` + `javac` + `d8.jar` + `apksigner.jar`) so it compiles and signs in **~3 seconds** directly on the OnePlus 15 inside Termux ARM64 *and* identically on GitHub Actions `ubuntu-latest`.

### Build & Test Locally (Termux ARM64 or Linux)
```bash
bash test.sh
bash build.sh
```
Output: `build/LTPO165-v<versionName>.apk` (v3 APK-signed, 4-byte aligned `resources.arsc`, packing all `classes*.dex`).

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
  - Signing secrets are passed via environment variables (`keytool -storepass:env KS_PASS -keypass:env KEY_PASS` and `apksigner sign --ks-pass env:KS_PASS --key-pass env:KEY_PASS`) so passwords never appear in `/proc/<pid>/cmdline` or `ps`.
  - **NEVER commit any `*.keystore` or `*.jks` file to git** (blocked in `.gitignore`).
- **GitHub Actions CI Secrets:** `KEYSTORE_BASE64`, `KEYSTORE_PASS`, `KEY_ALIAS`, `KEY_PASS`.
  - Every push to `main` builds & uploads a signed APK artifact; pushing tag `vX.Y.Z` publishes a signed GitHub Release after checking the tag and signing certificate.

### Termux ARM64 Toolchain Notes
- `aapt2`: native ARM64 `/data/data/com.termux/files/usr/bin/aapt2` (SDK's `aapt2` is x86_64).
- `d8` & `apksigner`: invoked via `java -cp "$BT/lib/d8.jar" com.android.tools.r8.D8` and `java -jar "$BT/lib/apksigner.jar"`.
- `zipalign`: Python 4-byte `resources.arsc` aligner embedded in `build.sh`, packing all `"$DEX"/classes*.dex`.
- Java: OpenJDK 21 compiling with `--release 11` against `$ANDROID_HOME/platforms/android-36/android.jar`.

---

## 2. Architecture Map (v2.5.3)

### Core Engine, Guards & Hardware Bridges (Zero Accessibility, Zero Mandatory Overlay, Zero Choreographer)
| File | Responsibility |
|---|---|
| `src/com/ltpo165/app/LtpoEngineService.java` | Foreground `specialUse` service running a single `THREAD_PRIORITY_DEFAULT` `HandlerThread` state machine (`OFF`, `BOOSTED`, `PARKED_LTPO`, `GAME_HOLD`, `SKIPPED_APP`, `DIM_GUARD`, `THERMAL_GUARD`). Combines Android 16 push listener (`DisplayManager.EVENT_TYPE_DISPLAY_REFRESH_RATE`), ColorOS VRR (`OplusVrrBridge`), optional Precision input timing (`PowerActivityProbe`), GPU motion (`OplusOifaceBridge`), incremental `UsageEvents` (`ForegroundTracker`/`PaymentTracker`), event-driven camera (`CameraManager.AvailabilityCallback`) and audio playback (`AudioManager.AudioPlaybackCallback`) listeners, conditional `ContentObserver` brightness tracking, `ThermalGuard`, immutable `Config` snapshots, release retries, and `stopSelf()` when Master is OFF. |
| `src/com/ltpo165/app/OplusRateBridge.java` | Cached binder bridge to `oplusscreenmode` (`tx 16` `PRIORITY_RATING_MODE = 140` primary, `tx 13` `PRIORITY_MEMC = 70` fallback) with single-retry transport wrapper, `classifyException()` refusal vs IPC-error taxonomy, and cache invalidation on truncated replies. |
| `src/com/ltpo165/app/DisplayVote.java` | Per-token route state machine (`NONE`/`HIGH`/`STANDARD`) keeping each vote on its original route until release is confirmed; latches `highDisabled` only on explicit refusal without stranding an uncertain vote. |
| `src/com/ltpo165/app/DisplayOwner.java` | Process-lifetime single `IBinder` token owner (`rateLock` serialized) shared across engine restarts and `MonitorService`; tracks `releaseEpoch` (odd while release is unconfirmed) so late shutdowns never release a replacement engine's vote and monitor intervals with uncertain votes are excluded. |
| `src/com/ltpo165/app/OplusVrrBridge.java` | Zero-permission bridge to `oplus_vrr_service` (`tx 69` `getRefreshRateInfo()` → `<reason>_<renderHz>_<modeHz>`) with zero-allocation inline ASCII float parser and 60 s failure cooldown circuit-breaker. |
| `src/com/ltpo165/app/OplusOifaceBridge.java` | Zero-permission bridge to `oplusoiface` (`tx 863` `getGpuLoad()`, normalized `[0..1]`) with 60 s failure cooldown circuit-breaker. |
| `src/com/ltpo165/app/ParkedGpu.java` | Pure rising-edge GPU detector (`GRACE_MS = 180 ms`, baseline arming at `80 ms`, `< 0.03` → `>= 0.14`) enabling rapid re-touch wakes in standard (non-Precision) mode without false boosts during post-release decay. |
| `src/com/ltpo165/app/PowerActivityProbe.java` | Zero-String-allocation raw-byte scanner over `IBinder.dumpAsync("power")` + `Os.poll` (`EINTR`-safe, 600 ms read timeout, reusable 8 KB buffer, zero helper threads) reading `mLastUserActivityTime(excludingAttention)` when one-time `DUMP` is granted. |
| `src/com/ltpo165/app/PowerDumpParser.java` | Reusable streaming ASCII byte parser for `PowerActivityProbe` (prefers `excludingAttention`, rejects `NoChangeLights`/identifier suffixes/overflow/future timestamps, detects `Permission Denial`). |
| `src/com/ltpo165/app/PowerProbeHealth.java` | Synchronized health/cooldown state machine for `PowerActivityProbe` (denial latch, 5-error threshold → 30 s cooldown, recovery on success/reset). |
| `src/com/ltpo165/app/BrightnessScale.java` | Shared `Settings.System.SCREEN_BRIGHTNESS` ceiling tracker (`config_screenBrightnessSettingMaximum`, monotonic expansion `4095` → `8191` → observed) and integer-rounded dim cutoff shared by `LtpoEngineService` and `MonitorService`. |
| `src/com/ltpo165/app/GuardSchedule.java` | Pure scheduling gate enforcing zero wakeups when destroyed, screen off, in Battery Saver, Master OFF, or blocked in `DIM_GUARD`/pending release (unless optional pill is visible). |
| `src/com/ltpo165/app/ThermalGuard.java` | Session-scoped thermal guard (`THERMAL_STATUS_SEVERE`); once `OnThermalStatusChangedListener` reports, eliminates worker IPC polling and sleeps with zero wakeups while thermally blocked (when pill is off). |
| `src/com/ltpo165/app/ForegroundTracker.java` | Overlap-window (`1 s`) idempotent `UsageEvents` (`ACTIVITY_RESUMED`/`ACTIVITY_STOPPED`/`ACTIVITY_DESTROYED`) visibility tracker handling split-screen/Flexible Window and translucent dialogs (fails closed to `""` on multi-window ambiguity or 64-component overflow). |
| `src/com/ltpo165/app/PaymentTracker.java` | Idempotent split-screen-aware tracker for visible payment/banking components (`Prefs.isPaymentComponent`, including NPCI `org.npci.upi.` & WhatsApp Payments class guards) across overlapping `UsageEvents` windows so translucent OTP/biometric dialogs never re-enable boost or pill. |
| `src/com/ltpo165/app/Prefs.java` | `SharedPreferences` (`ltpo165_prefs`) wrapper, fail-closed eligibility logic, O(1) Indian/global UPI, banking, brokerage & identity exclusion set (80+ apps + heuristic keywords + `org.npci.upi.`/`com.whatsapp.payments.`/`indiaupi` class checks), and expanded stock + third-party camera classification. |
| `src/com/ltpo165/app/BootReceiver.java` | Restores enabled `LtpoEngineService` and opt-in `MonitorService` on `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED`. |
| `src/com/ltpo165/app/LtpoTileService.java` + `TileRecovery.java` | Quick Settings tile backed by `TileRecovery` pure decision table for instant 1-tap ON/OFF toggle (`isStopping()`-aware), FGS failure safety, and direct unconfirmed-release retry without altering the Master switch. |

### Optional Battery Monitor
| File | Responsibility |
|---|---|
| `src/com/ltpo165/app/MonitorService.java` | Independent opt-in `specialUse` foreground service collecting event-driven boundaries (screen, power, Battery Saver, dark mode, controller config/mode changes) plus a single 5-minute interactive unplugged checkpoint. Does not start the engine; preserves monitoring during stock periods. |
| `src/com/ltpo165/app/MonitorStats.java` | Pure interval quality validator (`VALID`, `POWER`, `UNKNOWN_MODE`, `GAP`, `COUNTER`, `INTERRUPTED`, `BRIGHTNESS_SCALE`), `releaseEpoch` integrity check, defensive 0.5 ms-bucket `FrameMetrics` p95 histogram arithmetic, RFC 4180 CSV escaping with formula neutralization (`escapeCsvCell`), and matched-condition SQL `Filter` builder. |
| `src/com/ltpo165/app/MonitorStore.java` | Private local SQLite store (`monitor.db`, schema v2, 90-day retention, CSV export via SAF) serialized on a single background worker. Never backfills missed service time or mixes stock, 144 Hz, and 165 Hz. |
| `src/com/ltpo165/app/TrialSave.java` | One-shot acknowledgment bridge ensuring Still display tests report success only after the SQLite write commits and while the history generation is still current. |
| `src/com/ltpo165/app/MotionFrameWindow.java` | 8-slot ring buffer attributing `FrameMetrics` intended VSync timestamps to bounded scroll bursts (`-32 ms` lead, `+125 ms` tail); excludes first draws and clears on pause. |
| `src/com/ltpo165/app/MonitorActivity.java` | Owns the recording/comparison toggles, matched display condition filters, CSV export, and history deletion. |
| `src/com/ltpo165/app/SurfaceTestActivity.java` | Fullscreen 70-second Still display test (`#242424` dark gray / `#EDEDED` light gray: 10 s warm-up + 60 s measured trial), kept out of everyday totals. |

- No alarms, wake locks, or screen-off timer. `MotionActivity` observes only its own window while visible and recording. Keep engine work limited to existing transitions.
- Database schema 2 preserves v1 rows with unknown context. Match both SQL queries when changing filters.
- `bash test.sh` runs engine, owner, guard, foreground/payment, power-dump, tile-recovery, telemetry, monitor, frame-window, trial-save, and selection-animation assertions. For a smoke test, check recording with master off, manual mode switches, plug/unplug, lock/unlock, process restart, CSV export, and clear. See [docs/evaluation.md](docs/evaluation.md).

### UI Layer (Native Dark, Light & System Themes)
| File | Responsibility |
|---|---|
| `src/com/ltpo165/app/Ui.java` | Base Activity: edge-to-edge `WindowInsets`, custom animated `Toggle`, `Choices` segmented control, ripple cards, theme recreation. |
| `src/com/ltpo165/app/Appearance.java` | Dark / Light / System color tokens shared by Activities and the optional floating pill. |
| `src/com/ltpo165/app/Ribbon.java` | Folded dial artwork. Geometry is built on resize and transformed during peak selection by `SelectionMotion`. |
| `src/com/ltpo165/app/SelectionMotion.java` | Pure damped-overshoot lift/stretch motion curve driving peak/delay highlight travel and `Ribbon` dial turns (respects disabled system animations). |
| `src/com/ltpo165/app/Controller.java` | Clean UI ↔ `LtpoEngineService` facade using multi-listener `addListener`/`removeListener`. |
| `src/com/ltpo165/app/MainActivity.java` | Hero dashboard, Peak rate, Idle delay, App rules link, optional Floating indicator (requires Overlay + Usage Access), Low light guard, Motion test & Battery monitor links. |
| `src/com/ltpo165/app/AppsActivity.java` | Scope selector (`All apps` / `Selected only`), app list count, Hold peak in games, Skip camera. |
| `src/com/ltpo165/app/PickerActivity.java` | Searchable app list with async cached app icons (`LruCache`), select/clear tools (uses scoped `ACTION_MAIN` + `CATEGORY_LAUNCHER` `<queries>`). |
| `src/com/ltpo165/app/SettingsActivity.java` | Dark/Light/System selector, Usage access, Quick Settings tile installer, live controller stats, optional Precision mode ADB instructions. |
| `src/com/ltpo165/app/MotionActivity.java` | Smooth scrollable scale for feeling 165 Hz ↔ idle transitions and recording Android 12+ `FrameMetrics`. |

### Manifest, Privacy & Build Hardening
| File | Responsibility |
|---|---|
| `AndroidManifest.xml` | `minSdkVersion="29"`, `targetSdkVersion="36"`, `versionCode="11"`, `versionName="2.5.3"`. Zero `INTERNET`, zero `BIND_ACCESSIBILITY_SERVICE`, zero `QUERY_ALL_PACKAGES` (replaced with scoped `<queries>` for `ACTION_MAIN` + `CATEGORY_LAUNCHER`). References `@string/app_name`, `android:allowBackup="false"`, and `android:dataExtractionRules="@xml/data_extraction_rules"`. |
| `res/xml/data_extraction_rules.xml` | Excludes `database` (`monitor.db`) and `sharedpref` (`ltpo165_prefs.xml`) from both `<cloud-backup>` and `<device-transfer>` so Android 12–17 D2D transfers cannot leak 90-day usage/sleep history or user app rules. |
| `build.sh` | Zero-Gradle APK build with `|| true`-guarded SDK discovery, multi-dex `classes*.dex` packing, 4-byte `resources.arsc` alignment, and env-var password passing (`env:KS_PASS` / `env:KEY_PASS`) to `keytool` and `apksigner`. |

### ColorOS 17 Vendor `rateId` Table (OnePlus 15 `CPH2745`)
`0`=release/auto, `1`=90 Hz, `2`=60 Hz, `3`=120 Hz (1–120 Hz LTPO), `4`=144 Hz, `7`=165 Hz, `8`=185 Hz (OP16).

---

## 3. Live Verification Commands (via ADB)

Check engine state, active vote route, bridge health, and 16-entry transition ring buffer:
```bash
ADB="adb -s 127.0.0.1:35559"
$ADB shell "dumpsys activity service com.ltpo165.app/.LtpoEngineService"
```
Check real Qualcomm HWC ADFR min-FPS drops (`165 → 33 → 120 → 1`):
```bash
$ADB shell "logcat -b all -d | grep -E 'LTPO165|oplus-adfr2minfps: calculateMinfps|setAdfr2minfpsQsyncMode' | tail -n 40"
```
Check active SurfaceFlinger mode, `oplusscreenmode` votes, and `oplus_vrr_service` `tx 69`:
```bash
$ADB shell "dumpsys SurfaceFlinger | grep -E 'activeMode=|renderRate=' | head -n 4"
$ADB shell "dumpsys oplusscreenmode | grep -E 'mCurrentPickRate=|PRIORITY_' | head -n 8"
$ADB shell "service call oplus_vrr_service 69"
```
See [docs/research-and-optimizations.md](docs/research-and-optimizations.md) for the full 8-experiment on-device ADB diagnostic suite (push refresh callback verification, `tx 69` reason decoding, `sys_dynamic_frame_config.xml` animation ceiling, thermal priority mapping, dual-cell fuel gauge check, auto-brightness check, `dumpsys power --proto`, and `media.camera` baseline).

---

## 4. Strict Invariants (Do NOT Break!)

1. **NEVER declare or enable an `AccessibilityService`:** Sideloaded AccessibilityServices trigger Google Pay India's server-side reboot-latched payment block (`UNKNOWN_CONTROLLING`/`CAPTURING`).
2. **NEVER require `SYSTEM_ALERT_WINDOW` for the core engine:** Running a sideloaded app with granted overlay emits `UNKNOWN_OVERLAYS` in Play Integrity. Floating pill MUST remain opt-in, OFF by default, and gated on Usage Access so it auto-hides over banking/UPI apps (including NPCI UPI PIN screens).
3. **NEVER add `INTERNET` or `QUERY_ALL_PACKAGES`, and NEVER weaken backup/D2D exclusions:** Use scoped `<queries>` (`ACTION_MAIN` + `CATEGORY_LAUNCHER`) and keep `android:allowBackup="false"` + `res/xml/data_extraction_rules.xml` excluding `database` and `sharedpref` from both cloud backup and device-to-device transfer.
4. **NEVER use a background `Choreographer.FrameCallback` loop on ColorOS 17:** ColorOS 17 delivers synthetic 120/165 Hz VSync even on static 1 Hz screens, wasting ~500k wakeups/hr without distinguishing stillness.
5. **Zero wakeups when idle/off:** Screen OFF → 0 wakeups; Master OFF → release token + `stopSelf()`; `DIM_GUARD` / `THERMAL_GUARD` (with listener and no pill) → `return 0L` until observer/callback crosses threshold.
6. **Always release `displayToken` safely:** Guard `hold`/`release` via `DisplayOwner` (`rateLock` + `session` + `releaseEpoch` + `destroyed` flag), keep each vote on its original route (`DisplayVote`), and retry on unconfirmed release (`retryReleaseRunnable` / `TileRecovery`).
7. **ColorOS brightness is `0..4095`:** Always scale against `config_screenBrightnessSettingMaximum` with monotonic ceiling expansion (`BrightnessScale`).
