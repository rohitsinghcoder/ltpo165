<div align="center">

# LTPO 165

<p><strong>Rootless 165 Hz / 144 Hz dynamic refresh-rate controller for OnePlus 15 on ColorOS 17 — boosts during interaction, releases to stock adaptive LTPO when idle.</strong></p>

<p>
  <a href="https://github.com/rohitsinghcoder/ltpo165/releases/latest"><img src="https://img.shields.io/github/v/release/rohitsinghcoder/ltpo165?style=flat-square&label=Release&color=CD5124" alt="Latest Release"></a>
  <a href="https://github.com/rohitsinghcoder/ltpo165/actions/workflows/build-apk.yml"><img src="https://img.shields.io/github/actions/workflow/status/rohitsinghcoder/ltpo165/build-apk.yml?style=flat-square&label=Build%20%26%20Sign" alt="Build & Sign APK"></a>
  <img src="https://img.shields.io/badge/OnePlus%2015-ColorOS%2017-1F2328?style=flat-square" alt="OnePlus 15 · ColorOS 17">
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-16704D?style=flat-square" alt="MIT License"></a>
</p>

<p>
  <a href="#why-ltpo-165">Why LTPO 165</a> ·
  <a href="#screenshots">Screenshots</a> ·
  <a href="#how-it-works">How It Works</a> ·
  <a href="#getting-started">Getting Started</a> ·
  <a href="#battery-monitor">Battery Monitor</a> ·
  <a href="#building-from-source">Build</a>
</p>

<p>
  <a href="https://github.com/rohitsinghcoder/ltpo165/releases/latest"><strong>Download Latest Signed APK</strong></a> ·
  <a href="docs/evaluation.md">Battery Study Guide</a> ·
  <a href="https://rohit-singh-dev.vercel.app/#project/ltpo165">Portfolio Overview ↗</a>
</p>

<br>

<a href="docs/screens/cover.webp">
  <img src="docs/screens/cover.webp" width="780" alt="LTPO 165 on the OnePlus 15 showing 165 Hz boost active in dark mode and system refresh in light mode">
</a>

</div>

---

## Why LTPO 165

OnePlus lists an adaptive **1–120 Hz** operating range and up to **165 Hz** in gaming on the OnePlus 15. On the tested ColorOS 17 build (`CPH2745_17.0.2.301`), `/my_product/vendor/etc/multimedia_display_adfr2minfps_config.xml` separates the reserve 165 Hz mode from the normal 120 Hz mode: the 165 Hz reserve minimum-rate table only drops to **33 Hz** (and holds **165 Hz** on dim dark gray), whereas the normal 120 Hz table defines **1, 10, 30, and 120 Hz** across brightness and grayscale combinations.

Holding a forced 165 Hz vote continuously keeps the panel in that high-floor reserve mode. LTPO 165 instead requests **165 Hz or 144 Hz during active motion** via ColorOS's token-bound display service, then **releases its vote once motion settles** so ColorOS can drop back into its normal adaptive range — all without root, Shizuku, an `AccessibilityService`, or a mandatory overlay.

> [!NOTE]
> Neither the displayed peak rate, the optional floating indicator, nor ColorOS's render/mode snapshots measure physical panel frequency. ColorOS chooses the actual idle refresh rate and can stay above 1 Hz at low brightness.

---

## Highlights

- **Zero root, zero Accessibility, zero mandatory overlay, zero `INTERNET` permission** — The core controller works out of the box with no ADB setup and no network access; the signed release APK is ~112 KB with zero third-party dependencies.
- **Push-driven wake with VRR & GPU motion tracking** — Combines Android 16's `DisplayManager.EVENT_TYPE_DISPLAY_REFRESH_RATE`, ColorOS `oplus_vrr_service`, and `oplusoiface` GPU load without running a background `Choreographer` loop.
- **Token-safe display voting & release recovery** — Keeps one process-lifetime `IBinder` token across restarts, uses high-priority `tx 16` (`PRIORITY_RATING_MODE = 140`) with automatic fallback to `tx 13` (`PRIORITY_MEMC = 70`), retries unconfirmed releases, and pauses further boosts until ColorOS confirms release.
- **Zero-wakeup idle & hardware guards** — Suspends boosting automatically on screen off, lockscreen (Keyguard), Battery Saver, severe thermal throttling (`THERMAL_STATUS_SEVERE`), landscape audio/video playback, and optional **Low light guard** (scaled to ColorOS's `0..4095` brightness range).
- **App-aware & banking-safe rules** — Optional **Usage access** enables `All apps` (with exclusions) or `Selected only` mode, **Hold peak in games**, **Skip camera**, and split-screen-aware auto-yield across 50+ recognized Indian and global UPI/banking apps. Fails closed when explicit rules are set and foreground detection is unavailable.
- **Built-in Battery Monitor (`v2.5`)** — Independent, opt-in local SQLite recorder (`monitor.db`, 90-day retention, CSV export) comparing Stock vs. 144/165 Hz discharge in `mAh/h`, matched display conditions, Android 12+ Motion test `FrameMetrics`, and 70-second Still display tests.
- **Native Dark, Light & System UI** — Custom edge-to-edge native interface with animated peak/delay controls (respecting disabled system animations) and a 1-tap Quick Settings tile.

---

## Screenshots

On-device captures show a boost request in dark mode, a return to system refresh in light mode, and the Motion test, alongside previews of the Battery monitor (recording off, no history yet) and animated peak/delay controls. Labels reflect the controller's requested state rather than a physical panel frequency measurement.

<table>
  <tr>
    <td width="33%" align="center" valign="top">
      <a href="docs/screens/ltpo.webp"><img src="docs/screens/ltpo.webp" width="230" alt="LTPO 165 dark dashboard showing 165 Hz peak with boost active and two-second idle delay"></a><br>
      <sub><b>Boost Active (Dark)</b> — On-device capture with 165 Hz peak, 2 s idle delay, and Low light guard</sub>
    </td>
    <td width="33%" align="center" valign="top">
      <a href="docs/screens/ltpo-light.webp"><img src="docs/screens/ltpo-light.webp" width="230" alt="LTPO 165 light dashboard with refresh control returned to ColorOS system refresh"></a><br>
      <sub><b>System Refresh (Light)</b> — On-device capture after releasing control back to ColorOS</sub>
    </td>
    <td width="33%" align="center" valign="top">
      <a href="docs/screens/monitor.webp"><img src="docs/screens/monitor.webp" width="230" alt="Battery monitor preview with usage recording off and no drain history yet"></a><br>
      <sub><b>Battery Monitor</b> — Preview (recording off) comparing stock vs. 144/165 Hz drain</sub>
    </td>
  </tr>
</table>

<table>
  <tr>
    <td width="50%" align="center" valign="top">
      <a href="docs/screens/motion.webp"><img src="docs/screens/motion.webp" width="320" alt="Motion test scale showing active boost while swiping and idle return behavior"></a><br>
      <sub><b>Motion Test Scale</b> — On-device capture; swipe and hold still to test boost release and record Android 12+ FrameMetrics</sub>
    </td>
    <td width="50%" align="center" valign="top">
      <a href="docs/controls.gif"><img src="docs/controls.gif" width="320" alt="Animated preview of dragging the peak refresh rate and idle delay controls"></a><br>
      <sub><b>Controls in Motion</b> — Tap or drag peak rate and idle delay; highlight lifts, dial turns, and digits roll</sub>
    </td>
  </tr>
</table>

> Dragging the peak and delay controls previews the selection until you lift your finger. Animations use [`ValueAnimator`](https://developer.android.com/reference/android/animation/ValueAnimator#areAnimatorsEnabled()) and respect system disabled-animation settings.

---

## How It Works

`LtpoEngineService` runs a single `HandlerThread` state machine that serializes motion signals, foreground safety checks, and ColorOS display votes without waking the CPU while the screen is off, locked, in Battery Saver, or parked in `DIM_GUARD`.

```mermaid
flowchart TD
    S1["DisplayManager Push Listener (API 36)"] --> ENG["LtpoEngineService State Machine"]
    S2["OplusVrrBridge (oplus_vrr_service tx 69)"] --> ENG
    S3["OplusOifaceBridge (oplusoiface tx 863)"] --> ENG
    S4["PowerActivityProbe (Optional DUMP dumpAsync)"] -.-> ENG
    S5["ForegroundTracker + Guards (Keyguard / Thermal / Dim / Video / Payment)"] --> ENG

    ENG -->|"Motion or app switch"| BOOST["BOOSTED (165 or 144 Hz)"]
    ENG -->|"Game with Hold peak on"| GAME["GAME_HOLD (Peak rate)"]
    ENG -->|"Idle timeout or guard trigger"| PARK["PARKED_LTPO (Stock adaptive)"]
    ENG -->|"Payment / Camera / Excluded app"| SKIP["SKIPPED_APP (Yield to stock)"]
    ENG -->|"Below Low light guard cutoff"| DIM["DIM_GUARD (Zero-wakeup sleep)"]

    BOOST --> OWNER["DisplayOwner + DisplayVote (Single IBinder Token)"]
    GAME --> OWNER
    PARK -->|"Release vote"| OWNER
    SKIP -->|"Release vote"| OWNER
    DIM -->|"Release vote"| OWNER

    OWNER -->|"Primary: tx 16 (Priority 140)"| RATE["oplusscreenmode Binder Service"]
    OWNER -->|"Fallback: tx 13 (Priority 70)"| RATE
```

### Core Components

| Component | Interface / Mechanism | Role |
|---|---|---|
| [`OplusRateBridge`](src/com/ltpo165/app/OplusRateBridge.java) + [`DisplayVote`](src/com/ltpo165/app/DisplayVote.java) + [`DisplayOwner`](src/com/ltpo165/app/DisplayOwner.java) | `oplusscreenmode` (`tx 16` / `tx 13`) | Acquires and releases 165 Hz (`rateId=7`) or 144 Hz (`rateId=4`) on a single process-lifetime Binder token, keeping each vote on its original route until release is confirmed. |
| [`OplusVrrBridge`](src/com/ltpo165/app/OplusVrrBridge.java) | `oplus_vrr_service` (`tx 69`) | Zero-permission, zero-allocation parser for `<reason>_<renderHz>_<modeHz>` with a 60 s failure cooldown. Detects ColorOS idle (`<= 65 Hz`) and wake edges (`>= 85 Hz`). |
| [`OplusOifaceBridge`](src/com/ltpo165/app/OplusOifaceBridge.java) | `oplusoiface` (`tx 863`) | Zero-permission normalized GPU load probe used for inertial fling coasting, continuous scroll extension, and rapid post-release re-touch wakes. |
| [`PowerActivityProbe`](src/com/ltpo165/app/PowerActivityProbe.java) | `IBinder.dumpAsync("power")` + `Os.poll` | Optional Precision Mode reader (600 ms timeout, zero helper threads, reusable 8 KB byte buffer) scanning `mLastUserActivityTime(excludingAttention)` for exact drag tracking and 65 ms false-wake rejection. |
| [`ForegroundTracker`](src/com/ltpo165/app/ForegroundTracker.java) + [`PaymentTracker`](src/com/ltpo165/app/PaymentTracker.java) | `UsageEvents` (`ACTIVITY_RESUMED` / `ACTIVITY_STOPPED`) | Overlap-window idempotent visibility tracker handling split-screen and translucent dialogs so payment apps, cameras, games, and user rules stay accurate. |

---

## Getting Started

### 1. Install

Download the latest signed APK (`LTPO165-v*.apk`) from [GitHub Releases](https://github.com/rohitsinghcoder/ltpo165/releases/latest) and install it directly on your device (or via `adb install -r LTPO165-v*.apk`). Upgrading over an existing signed release preserves preferences and granted permissions.

### 2. Configure & Use

- **Peak rate & idle delay:** Pick **144 Hz** or **165 Hz** and an idle delay of **1 s, 1.5 s, 2 s, 3 s, or 5 s** (continuous motion extends the delay). Open **Motion test** to verify boost and idle-release feel on device.
- **Quick toggle & themes:** Use the main **Dynamic refresh** switch or the **Quick Settings tile** (addable from **Settings**) to return immediately to stock control. Choose **Dark**, **Light**, or **System** appearance in **Settings**.
- **Release recovery (`Release unconfirmed`):** If ColorOS has not confirmed release of the previous display vote, LTPO 165 blocks further boosts and displays **Release unconfirmed**. Tap the **Quick Settings tile** to retry release without changing your master switch.

### 3. Permissions & Optional Modes

| Feature | Permission / Setup | Default | Behavior |
|---|---|---|---|
| **Core dynamic controller** | None (ColorOS VRR + GPU + DisplayListener) | **Enabled** | Works out of the box with zero ADB, root, Accessibility, or overlay. |
| **App rules, game hold, camera & payment yield** | Usage access (`PACKAGE_USAGE_STATS`) | Optional | Required for exclusions, **Selected only** mode, **Hold peak in games**, **Skip camera**, and payment-app yielding. If explicit app restrictions are configured and app identification fails, boosts pause until the foreground app is known. |
| **Floating indicator** | Usage access + Overlay (`SYSTEM_ALERT_WINDOW`) | **Off** | Shows requested state (`165 Hz`, `LTPO`, `DIM`, `STOCK`, `RETRY`) and auto-hides on lockscreen and recognized payment apps. Keep off if you use sensitive banking/UPI apps. |
| **Precision Mode** | One-time ADB `android.permission.DUMP` | Optional | Enables exact continuous hold-and-drag timing, speculative false-wake verification, and 60 Hz-capped app touch detection. Persists with USB debugging turned off. |
| **Battery monitor notification** | Notifications (`POST_NOTIFICATIONS`) | Optional | Allows Android 13+ to display the monitor's **Stop recording** action. |

#### Enabling Precision Mode (Optional, One-Time ADB)

Standard mode requires no ADB. Precision mode uses `DUMP`, which is a broad diagnostic permission — only grant it to a build you trust. From an authorized ADB connection, if your device permits it:

```bash
# Grant Precision Mode
adb shell pm grant com.ltpo165.app android.permission.DUMP

# Revoke Precision Mode
adb shell pm revoke com.ltpo165.app android.permission.DUMP
```

Turn USB debugging off once finished.

---

## Battery Monitor

LTPO 165 includes an opt-in, local-only battery and smoothness comparison tool introduced in **v2.4–v2.5**. Open **Battery monitor → Record usage** to opt in.

The recorder runs as an independent service (`MonitorService`) inside the same APK so it stays active even while **Dynamic refresh** is turned off — keeping stock baselines and dynamic periods under the exact same observer without ever modifying your refresh settings automatically.

### How to Run a Fair Comparison

1. Turn **Record usage** on, then toggle **Dynamic refresh** off to gather a stock baseline while unplugged.
2. Repeat similar daily activities with **Dynamic refresh** on, keeping your chosen peak rate and idle delay fixed. For a longer four-week comparison, run stock in weeks 1 and 4 and dynamic in weeks 2 and 3.
3. Review whole-phone discharge in **mAh/h** (from `BATTERY_PROPERTY_CHARGE_COUNTER`) over **7, 28, or 90 days**, split into **Screen on** and **Screen off**. Switching the **144 Hz / 165 Hz** comparison toggle only filters historical data.
4. Open **Match conditions** to filter past intervals by background (`Everyday`, `Gray test`, `Light test`), brightness band (`Dim` / `Higher`), brightness control (`Manual` / `Auto`), system theme (`Light` / `Dark`), and idle delay. Historical filters never touch the live controller.
5. Swipe the **Motion test** scale while unplugged in each mode to record Android 12+ [`FrameMetrics`](https://developer.android.com/reference/android/view/FrameMetrics) (mean frame duration, p95 from merged 0.5 ms buckets, past-deadline %, and lost reports) alongside boosts, false wakes, app CPU (s/h), and request errors.
6. Run **Still display test** to hold solid dark gray (`#242424`) or light gray (`#EDEDED`) fullscreen for **70 seconds** (10 s settling + 60 s measurement) at a fixed manual brightness. Dark gray and light results stay separate and out of everyday totals.

### Data Quality & Privacy

- Charging sessions, unsupported counters, discontinuities, and intervals affected by an unconfirmed release are automatically excluded from drain totals; opening the monitor closes the active interval.
- Uses event boundaries plus a single 5-minute interactive unplugged checkpoint — no wake locks, no alarms, and no screen-off timer.
- All aggregates stay in a private local SQLite database (`monitor.db`, 90-day rolling expiration) with **no package names, screen contents, or network uploads**. Export via the Android file picker (`LTPO165-history.csv`), or clear history to stop recording while keeping prior exports intact.

> [!IMPORTANT]
> **v2.5.2 & v2.5.1 notes:** Version 2.5.2 displays the average brightness setting alongside its scale maximum (hiding incompatible/unknown brightness averages while preserving valid battery measurements) and attributes **Motion test** frames by intended display time. Version 2.5.1 corrects the **Dim** and **Higher** filters for both existing and new readings — recheck comparisons made with those filters in v2.5.0. Still display tests now report success only after the reading is written to SQLite.

Read [docs/evaluation.md](docs/evaluation.md) for full methodology, CSV column definitions, and interpretation caveats before drawing battery conclusions.

---

## Building from Source

LTPO 165 uses a **zero-Gradle, zero-dependency** native build pipeline (`aapt2` + `javac --release 11` + `d8.jar` + `apksigner.jar`) that compiles and signs in **~3 seconds** natively in **Termux (ARM64)** and on **Linux x86_64** (requires JDK 21, Python 3, and Android SDK platform 36 + build-tools).

```bash
# Run pure-JVM unit tests (engine, display token owner, foreground/payment tracker, monitor, animations)
bash test.sh

# Compile, align, and sign build/LTPO165-v<versionName>.apk
bash build.sh

# Install over an existing build (preserves settings when signed with the same key)
adb install -r build/LTPO165-*.apk
```

<details>
<summary><strong>Live ADB diagnostics, signing options, and repository layout</strong></summary>

### Live Engine Diagnostics

Inspect live state, active vote route, bridge health, and the 16-entry transition ring buffer:

```bash
adb shell dumpsys activity service com.ltpo165.app/.LtpoEngineService
```

Inspect ColorOS SurfaceFlinger mode, `oplusscreenmode` votes, and `oplus_vrr_service` snapshots:

```bash
adb shell "dumpsys SurfaceFlinger | grep -E 'activeMode=|renderRate=' | head -n 4"
adb shell "dumpsys oplusscreenmode | grep -E 'mCurrentPickRate=|PRIORITY_' | head -n 8"
adb shell "service call oplus_vrr_service 69"
```

### Signing Keystore Configuration

`build.sh` resolves signing keys in order: `$LTPO165_KEYSTORE` → `~/.ltpo165/ltpo165.keystore` → `./debug.keystore` (auto-generated if absent). Override credentials via `LTPO165_KEYSTORE_PASS`, `LTPO165_KEY_ALIAS`, and `LTPO165_KEY_PASS`.

### Repository Structure

```text
ltpo165/
├── AndroidManifest.xml          # minSdk 29, targetSdk 36, zero INTERNET / AccessibilityService
├── build.sh                     # ~3s zero-Gradle APK build, 4-byte alignment, v3 signing
├── test.sh                      # Pure-JVM test runner (engine, owner, foreground, monitor, motion)
├── src/com/ltpo165/app/
│   ├── LtpoEngineService.java   # Single-thread dynamic LTPO state machine & guards
│   ├── OplusRateBridge.java     # oplusscreenmode tx 16 (prio 140) / tx 13 (prio 70) binder bridge
│   ├── DisplayVote.java         # Per-token route state & fallback semantics
│   ├── DisplayOwner.java        # Process-lifetime token owner & release-epoch tracking
│   ├── OplusVrrBridge.java      # Zero-allocation oplus_vrr_service (tx 69) reader
│   ├── OplusOifaceBridge.java   # oplusoiface (tx 863) GPU load bridge
│   ├── PowerActivityProbe.java  # Optional zero-allocation DUMP/Os.poll activity probe
│   ├── ForegroundTracker.java   # Overlap-safe UsageEvents activity visibility tracker
│   ├── PaymentTracker.java      # Split-screen-aware payment/banking component guard
│   ├── MonitorService.java      # Independent opt-in battery comparison service
│   ├── MonitorStore.java        # Local SQLite (monitor.db, schema v2) & CSV exporter
│   ├── MonitorStats.java        # Interval quality validation & FrameMetrics histogram math
│   ├── MainActivity.java        # Native dashboard, Ribbon dial & timing controls
│   ├── MonitorActivity.java     # Battery comparison UI, matched filters & export
│   ├── SurfaceTestActivity.java # 70s solid dark-gray / light-gray still display test
│   ├── MotionActivity.java      # Scrollable tick scale + Android 12+ FrameMetrics capture
│   ├── AppsActivity.java        # All-apps / Selected-only rules, game hold, camera skip
│   ├── PickerActivity.java      # Searchable installed-app picker with async icon cache
│   ├── SettingsActivity.java    # Appearance, Usage access, QS tile, live stats, Precision setup
│   ├── LtpoTileService.java     # 1-tap Quick Settings toggle & unconfirmed-release retry
│   ├── BootReceiver.java        # Restores enabled engine & opt-in monitor on boot/update
│   └── Prefs.java               # Preferences & banking/camera package classification
├── test/                        # Pure-JVM test suites (DisplayOwner, Foreground, Monitor, Selection, TrialSave)
├── res/                         # Vector drawables, strings, styles
├── docs/                        # Evaluation guide & UI screenshots
└── .github/workflows/           # Automated CI test, signed APK build & GitHub Release workflow
```

</details>

---

## Compatibility & Limitations

- **Firmware-specific interfaces:** Built and verified for the **OnePlus 15 (`CPH2745`) on ColorOS 17**. Vendor Binder calls (`oplusscreenmode`, `oplus_vrr_service`, `oplusoiface`) rely on non-SDK interfaces that can change across ColorOS OTAs or be absent on other devices.
- **Heuristics:** Landscape audio (`AudioManager.isMusicActive()`) is used as a video heuristic and can also suppress boosts while listening to music in landscape; portrait video can still trigger GPU activity.
- **Payment & banking safety:** Core mode uses zero Accessibility and zero overlay to minimize friction, and optional Usage Access yields automatically in recognized payment apps. Even so, payment detection is best-effort and compatibility with any specific bank or UPI app cannot be guaranteed — keep the floating indicator off if you use sensitive apps.
- **No physical panel Hz claim:** Always treat the UI status and ColorOS snapshots as requested/reported software states rather than hardware panel telemetry.

---

## Documentation & License

- [docs/evaluation.md](docs/evaluation.md) — Battery monitor methodology, CSV schema, and 4-week study guide.
- [INTENT.md](INTENT.md) — Hardware observations, banking-safety evolution, and architectural invariants.
- [AGENTS.md](AGENTS.md) — Developer runbook, Termux/CI toolchain notes, and ADB verification commands.
- [LICENSE](LICENSE) — Released under the [MIT License](LICENSE).
