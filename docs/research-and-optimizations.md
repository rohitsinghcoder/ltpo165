# LTPO 165 — OnePlus 15 (`CPH2745`) Hardware Research, Optimization Architecture & On-Device Diagnostic Playbook

This document is the deep technical companion to [INTENT.md](../INTENT.md), [AGENTS.md](../AGENTS.md), and [docs/evaluation.md](evaluation.md). It consolidates verified OnePlus 15 (`CPH2745`, BOE X3, Snapdragon SM8850) and ColorOS 17 / Android 17 hardware/firmware findings, the Play Integrity and Indian UPI/banking threat model, the engineering optimizations implemented in **v2.5.3**, eight copy-pasteable on-device ADB experiments with concrete decision rules, and an evidence-gated roadmap.

> [!NOTE]
> Firmware configuration tables, Binder vote states, and ColorOS render/mode snapshots describe **software policy and requested rates**, not direct optical/oscilloscope measurements of physical OLED scanout frequency. Always validate panel behavior and whole-phone energy impact using the on-device experiments in Section 4 and paired trials in [docs/evaluation.md](evaluation.md).

---

## 1. OnePlus 15 (`CPH2745` / BOE X3 / SM8850) & ColorOS 17 Hardware/Firmware Realities

### 1.1 Dual DSI Clock Domains & Why 165 Hz Cannot Drop to 1 Hz Natively

Verified from the OnePlus 15 official kernel devicetree (`OnePlusOSS/android_kernel_modules_and_devicetree_oneplus_sm8850`, panels `AD296`/`AA601`, BOE X3 LTPO backplane) and live `/my_product/vendor/etc/multimedia_display_adfr2minfps_config.xml` on `CPH2745_17.0.2.301`:

| Mode Family | DSI Link Clock | Kernel ADFR Mapping Table | Idle Floor (>50 nits) | Idle Floor (<=50 nits, Dark Gray `mRgbInfo=1`) | Idle Floor (<=20 nits, Light UI) |
|---|---:|---|---|---|---|
| **60 / 90 / 120 Hz** (Normal) | **1112.6 MHz** | Full `oplus,adfr-min-fps-mapping-table` (`1, 10, 30, 120`) | **1 Hz** | 30 / 120 Hz (OLED flicker clamp) | 10 Hz |
| **144 / 165 Hz** (Reserve) | **1363.2 MHz** (+22.5%) | `oplus,adfr-min-fps-mapping-table` **omitted**; selected as reserve mode | **33 Hz** (`165 / 5` Qsync floor) | **165 Hz** (zero drop!) | 33–165 Hz |

Key hardware consequences:
1. **Why permanent "Force 165 Hz" drains battery:** Holding a continuous 165 Hz vote pins the DDIC and DSI PHY in the **1363.2 MHz** reserve clock domain where `multimedia_display_adfr2minfps_config.xml` only defines `{33, 165}` as minimum rates — never `1 Hz` — and clamps dark-gray dim screens (`<=50 nits`) straight at `165 Hz` to prevent visible low-nit LTPO luminance flicker on the BOE X3 backplane. (By contrast, OnePlus 16 achieves native 1–165 Hz via an upgraded BOE X4 backplane + Display P4 driver IC.)
2. **Why LTPO 165's dynamic acquire/release works without root:** Requesting `rateId=7` (`165 Hz`) via `oplusscreenmode` switches into the 1363.2 MHz domain in **~22–35 ms** during active motion; releasing (`false, 0, token`) drops back to the 1112.6 MHz normal domain in **~15–38 ms**, re-enabling Qualcomm SDM / `oplus-adfr2minfps` drops down to `mMinfps = 1 Hz`.
3. **Why Low Light Guard exists:** Below ~50 nits (roughly 45–50% on Android's logarithmic slider; default `50/255` ≈ `803/4095` on ColorOS's `0..4095` brightness scale), releasing from 165 Hz to 120 Hz produces smaller idle gains on dark gray (since ColorOS intentionally holds 30–120 Hz for flicker control) and amplifies subtle gamma shifts during frequent 165 ↔ 120 Hz switches in a dark room. `DIM_GUARD` suspends boosting and sleeps with zero wakeups until `SCREEN_BRIGHTNESS` rises above the cutoff.

### 1.2 `sys_dynamic_frame_config.xml` & the 120 fps ColorOS Animation Ceiling

Physical display mode (`modeHz = 165`) and software frame submission (`renderHz`) are decoupled on ColorOS 17:
- ColorOS's dynamic frame-rate policy (`/my_product/vendor/etc/sys_dynamic_frame_config.xml` and `OplusVrr` heuristics) can cap system transitions, launcher gestures, or specific non-game app categories to **120 fps** even while the physical scanout mode is **165 Hz**.
- When an app submits at `120 fps` into a `165 Hz` scanout, `165 / 120 = 1.375` produces a non-integer cadence (alternating 1-VSync `6.06 ms` and 2-VSync `12.12 ms` holds) while paying the 1363.2 MHz DSI link overhead.
- Use **Experiment 3** (Section 4.3) to verify which apps and system animations genuinely render at `~6.06 ms` (`165 fps`) vs getting clamped to `~8.33 ms` (`120 fps`) on your current ColorOS build.

### 1.3 ColorOS 17 `oplusscreenmode` Priority Ladder

`com.oplus.screenmode.IOplusScreenMode` arbitrates competing refresh-rate votes by integer priority (`mCurrentPickRate`). On `CPH2745` ColorOS 17, bytecode analysis confirms the following ladder:

```mermaid
flowchart BT
    P70["Priority 70: PRIORITY_MEMC (tx 13 requestRefreshRateWithToken — Fallback)"]
    P80["Priority 80: PRIORITY_THERMAL (ColorOS Thermal Governor)"]
    P85["Priority 85: PRIORITY_LAUNCHER_REQUEST (Launcher / Recents)"]
    P90["Priority 90: PRIORITY_START_ANIMATION_BOOST (App Launch Transitions)"]
    P121["Priority 121: PRIORITY_AOD (Always-On Display)"]
    P130["Priority 130: PRIORITY_FOD (Fingerprint-On-Display)"]
    P140["Priority 140: PRIORITY_RATING_MODE (tx 16 enterPSModeOnRateWithToken — Primary)"]

    P70 --> P80 --> P85 --> P90 --> P121 --> P130 --> P140
```

| Priority | Slot / Constant | Source / Binder Transaction | Interaction with LTPO 165 |
|---:|---|---|---|
| **70** | `PRIORITY_MEMC` (`memc70`) | `tx 13` `requestRefreshRateWithToken(boolean, int, IBinder)` | Automatic fallback in `DisplayVote` if `tx 16` is refused. Automatically yields to thermal (`80`), but loses to launcher (`85`) and app-start (`90`), causing 165 → 120 Hz dips on every home swipe and app launch. |
| **80** | `PRIORITY_THERMAL` | ColorOS thermal daemon | Outranks `tx 13` (`70`), but is **outranked by `tx 16` (`140`)**. Because `tx 16` overrides `80`, LTPO 165 **must** enforce `ThermalGuard` in software. |
| **85** | `PRIORITY_LAUNCHER_REQUEST` | ColorOS Launcher | Requests 120 Hz on home/recents gestures; outranked by `tx 16` (`140`) so launcher navigation stays 165 Hz. |
| **90** | `PRIORITY_START_ANIMATION_BOOST` | WindowManager / ActivityStarter | Requests 120 Hz on activity open/close; outranked by `tx 16` (`140`) so transitions stay 165 Hz. |
| **121** | `PRIORITY_AOD` | Always-On Display | Outranked by `tx 16` (`140`). Guarded by immediate release on `ACTION_SCREEN_OFF` and Keyguard lock. |
| **130** | `PRIORITY_FOD` | Fingerprint-On-Display | Outranked by `tx 16` (`140`). Holding `tx 16` on lockscreen can interfere with FOD HBM/refresh sync; guarded strictly via `isKeyguardLocked()` + `ACTION_USER_PRESENT`. |
| **140** | `PRIORITY_RATING_MODE` (`ps140_token`) | `tx 16` `enterPSModeOnRateWithToken(boolean, int, IBinder)` | Primary route in `OplusRateBridge`. Linked to Binder `DeathRecipient` (case 140), so process death automatically clears the vote. |

**Vendor `rateId` mapping (`CPH2745` ColorOS 17):** `0` = release/auto, `1` = 90 Hz, `2` = 60 Hz, `3` = 120 Hz (1–120 Hz LTPO), `4` = 144 Hz, `7` = 165 Hz, `8` = 185 Hz (OnePlus 16).

### 1.4 Why `Surface.setFrameRate` / `preferredRefreshRate` Cannot Bypass ColorOS's Allowlist

Standard Android SDK rate-hint APIs (`Surface.setFrameRate()`, `SurfaceControl.Transaction.setFrameRate()`, `WindowManager.LayoutParams.preferredRefreshRate`, and `preferredDisplayModeId`) cannot replace `oplusscreenmode`:
1. **ColorOS allowlist clamping:** ColorOS's `OplusRefreshRatePolicy` intercepts SurfaceFlinger's `RefreshRateSelector` layer votes and clamps any package not listed in ColorOS's hardcoded 165 Hz game allowlist (`sys_high_fps_game_list`) to the 120 Hz normal display mode.
2. **No cross-app surface authority:** A zero-overlay background service owns no visible window over third-party apps; creating an invisible 1×1 `TYPE_APPLICATION_OVERLAY` window just to attach `preferredRefreshRate` would BOTH still be clamped by ColorOS's allowlist AND trigger Play Integrity `UNKNOWN_OVERLAYS`!
3. **Token-bound Binder arbitration:** `oplusscreenmode` `tx 16` / `tx 13` is the only rootless mechanism that elevates global `mCurrentPickRate` to 144/165 Hz across arbitrary apps with kernel-enforced `DeathRecipient` cleanup.

### 1.5 Android 17 `DisplayManager.getBrightness()` & the `MANAGE_DISPLAYS` Permission Wall

- On Android 16/17, `DisplayManager.getBrightness(displayId)` (which returns the live post-ALS auto-brightness luminance scalar `[0.0..1.0]`) is gated behind privileged/signature permission `android.permission.MANAGE_DISPLAYS` — inaccessible to third-party apps without root/Shizuku.
- LTPO 165 therefore reads `Settings.System.SCREEN_BRIGHTNESS` via a debounced `ContentObserver` (`200 ms`) and normalizes it with `BrightnessScale` against `config_screenBrightnessSettingMaximum` (`4095` on OnePlus 15, monotonically expanding to `8191` or observed ceiling if an OTA rescales it).
- Under Auto-Brightness, `Settings.System.SCREEN_BRIGHTNESS` may lag or reflect the slider bias rather than instantaneous nit output — **Experiment 6** verifies how closely they track on `CPH2745`.

### 1.6 60 fps Non-Integer 2.75× Judder on 165 Hz Panels

Forcing 165 Hz during 24/30/60 fps media or 60 Hz-capped apps degrades visual smoothness due to non-integer pulldown ratios:

| Content Rate | On 120 Hz (Stock) | On 144 Hz | On 165 Hz | Visual Impact at 165 Hz |
|---|---:|---:|---:|---|
| **60 fps** (video / 60 Hz apps) | **2.00×** (exact 2:2) | 2.40× (3:2:2:3) | **2.75×** (3:3:3:2) | Every 4th frame holds `12.12 ms` instead of `18.18 ms` — perceptible micro-judder on pans |
| **30 fps** (video) | **4.00×** (exact) | 4.80× | **5.50×** (6:5) | Visible judder on smooth horizontal pans |
| **24 fps** (cinema) | **5.00×** (exact) | **6.00×** (exact) | **6.875×** (7×7 + 1×6) | Periodic single-VSync hitch every 8 frames |

Yielding to stock 120 Hz during video playback and avoiding needless boosts in 60 Hz-capped apps (`seenHighHzPkgs`) simultaneously saves 1363.2 MHz DSI power **and** restores exact integer frame pacing.

### 1.7 Dual-Cell 7,300 mAh Silicon-Carbon Battery & Voltage Sag Bias

The OnePlus 15 uses a ~7,300 mAh silicon-carbon battery pack (typically dual-cell SuperVOOC architecture). Comparing battery drain strictly in `mAh/h` (`BATTERY_PROPERTY_CHARGE_COUNTER`) introduces a known physical bias:
- True electrical energy is `E = ∫ V(t) · I(t) dt` (`mWh`), whereas the fuel-gauge charge counter integrates `Q = ∫ I(t) dt` (`µAh`).
- Because the PMIC buck regulators deliver roughly constant wattage `P = V · I` to the SoC and display, as cell voltage drops across discharge (e.g., `~4.45 V` near 100% SoC down to `~3.65 V` near 15% SoC, or double in 2S series), current draw `I = P / V` increases by **~22%** at low SoC for the **exact same workload power**!
- Additionally, heavy bursts (5G uplink, peak brightness, gaming) induce transient IR voltage sag (`ΔV = I · R_int`), inflating `mAh/h` further at low SoC.
- **Implication:** Always compare Stock vs. Dynamic across similar SoC bands (and check 1S vs. 2S `charge_counter` scaling via **Experiment 5**). Adding `EXTRA_VOLTAGE` to `monitor.db` (Section 5.1) removes this bias permanently via trapezoidal `mWh/h`.

---

## 2. Play Integrity & Indian UPI/Banking Safety Posture

Indian UPI and retail banking apps (Google Pay India, Axis Mobile, HDFC Bank, YONO SBI, iMobile Pay, PhonePe, Paytm, BHIM) combine **Google Play Integrity API** verdicts with client-side anti-tamper / tapjacking heuristics.

### 2.1 Play Integrity `appAccessRiskVerdict` Signal Matrix

Play Integrity's `environmentDetails.appAccessRiskVerdict.appsDetected` inspects *device-wide* installed and active apps, distinguishing Play-distributed (`KNOWN_*`) from sideloaded (`UNKNOWN_*`) apps:

| Signal | Trigger Condition | Banking / UPI Risk | LTPO 165 Posture |
|---|---|---|---|
| `UNKNOWN_CONTROLLING` | Sideloaded app with enabled `AccessibilityService` (`canPerformGestures`) | **Critical** — triggers GPay India server-side reboot-latched *"Payments blocked for safety"* | **Eliminated structurally** (zero `AccessibilityService` in manifest since v2.0) |
| `UNKNOWN_CAPTURING` | Sideloaded app capturing screen or Accessibility `canRetrieveWindowContent` | **Critical** — blocks UPI PIN & screen entry | **Eliminated structurally** (no MediaProjection, no Accessibility) |
| `UNKNOWN_OVERLAYS` | Sideloaded app granted `SYSTEM_ALERT_WINDOW` / displaying overlay | **High** — triggers tapjacking / `FLAG_WINDOW_IS_PARTIALLY_OBSCURED` blocks | **OFF by default**, never needed by core engine; opt-in pill requires Usage Access and detaches immediately over payment/lockscreen/unknown apps |
| `UNKNOWN_INSTALLED` | Sideloaded APK present on device | Low alone; amplified if app requests sensitive permissions (`QUERY_ALL_PACKAGES`, `INTERNET`, `READ_SMS`) | **Zero `INTERNET`**, **zero `QUERY_ALL_PACKAGES`** (scoped `<queries>` in v2.5.3) |

### 2.2 Five-Layer Banking Defense in LTPO 165 (v2.5.3)

1. **Zero Accessibility & Zero Mandatory Overlay:** The core controller uses only zero-permission ColorOS Binder bridges (`oplusscreenmode`, `oplus_vrr_service`, `oplusoiface`) and Android 16 `DisplayManager` refresh listeners. Neither `BIND_ACCESSIBILITY_SERVICE` nor `INTERNET` exists anywhere in `AndroidManifest.xml`.
2. **Developer-Options-OFF `DUMP` Persistence (Optional Precision Mode):** Standard Mode requires zero ADB. If the user opts into Precision Mode via one-time `adb shell pm grant com.ltpo165.app android.permission.DUMP`, Android persists that grant across reboots **after USB Debugging and Developer Options are turned completely OFF**. Keeping Developer Options OFF satisfies Indian banking apps (Axis Mobile, HDFC, YONO SBI) that actively check `Settings.Global.ADB_ENABLED` and `DEVELOPMENT_SETTINGS_ENABLED`.
3. **Scoped `<queries>` Replacing `QUERY_ALL_PACKAGES` (v2.5.3):** Banking anti-fraud SDKs frequently flag sideloaded apps that hold `QUERY_ALL_PACKAGES` as potential banking-trojan reconnaissance tools. Replacing it with a narrow `<queries>` intent for `ACTION_MAIN` + `CATEGORY_LAUNCHER` keeps `PickerActivity` and `CATEGORY_GAME` detection 100% functional while eliminating broad non-launcher package enumeration.
4. **NPCI `org.npci.upi.` & WhatsApp Payments Class-Level Guard + `PaymentTracker` Split-Screen Safety:** Many Indian non-bank apps embed NPCI's Common Library (`org.npci.upi.security.pinactivitycomponent.*` / `org.npci.upi.*`) to render the UPI PIN pad inside their own package name, and WhatsApp hosts UPI under `com.whatsapp.payments.*` / `indiaupi`. Pairing component-class matching (`Prefs.isPaymentComponent(pkg, cls)`) with an expanded **80+ curated Indian/global banking, UPI, brokerage, and identity package set** (covering GPay, PhonePe, Paytm, BHIM, CRED, Axis, HDFC, YONO/YONO Business, ICICI, Kotak, Groww, Zerodha Kite/Coin, DigiLocker, mAadhaar, Angel One, Upstox, Tata Neu, JioFinance, etc.) plus keyword heuristics (`bank`, `.upi`, `paisa`, `payzapp`, `imobile`) inside `PaymentTracker` ensures LTPO 165 immediately releases display votes and hides any optional overlay even when:
   - UPI PIN opens inside an unrecognized e-commerce/utility app or WhatsApp Payments;
   - A translucent SMS-OTP dialog or biometric prompt pauses the bank activity (tracked via `ACTIVITY_RESUMED` vs `ACTIVITY_STOPPED`/`ACTIVITY_DESTROYED` rather than `ACTIVITY_PAUSED`);
   - A banking app runs in ColorOS Split-Screen or Flexible Window alongside another app.
5. **Android 12–17 Backup & D2D Data Isolation (`res/xml/data_extraction_rules.xml`):** On Android 12+, `android:allowBackup="false"` disables cloud backup but **does not** block USB/Wi-Fi Device-to-Device (D2D) transfers. Excluding `database` (`monitor.db`) and `sharedpref` (`ltpo165_prefs.xml`) from both `<cloud-backup>` and `<device-transfer>` guarantees 90-day usage/sleep timestamps and app rules never leak during phone migration.

---

## 3. What Was Implemented in This PR (`v2.5.3`)

Version **2.5.3** (`versionCode="11"`, clean sideload upgrade over `v2.5.2`) targets five optimization areas while strictly preserving all v2.x zero-Accessibility, zero-overlay, and zero-`INTERNET` invariants:

### 3.1 Battery & Wakeup Reduction
- **Event-driven camera & media callbacks:** Moving camera and audio/video detection onto `CameraManager.AvailabilityCallback` and `AudioManager.AudioPlaybackCallback` (alongside expanded third-party camera package detection in `Prefs.isCameraPackage` for GCam, Snapcam, Open Camera, Blackmagic Camera, ProShot, and MotionCam Pro) eliminates blind polling and reduces false landscape-music video suppression compared to relying solely on periodic `AudioManager.isMusicActive()` checks.
- **Push-first & zero-wakeup sleep discipline:** `GuardSchedule` and `ThermalGuard` guarantee `0` timer wakeups when Master is OFF (`stopSelf()`), screen is OFF, Keyguard is locked, Battery Saver is ON, `DIM_GUARD` is active (pill off), or `THERMAL_GUARD` is active with listener coverage (pill off).
- **Adaptive static backoff & IPC throttling:** Progressive backoff across parked VRR/120 Hz/skipped-app tiers, cached `AppOpsManager` / `DUMP` permission TTLs (`60 s`), and state-aware `UsageEvents` TTLs (`150 ms` launch burst → `500 ms` active → `8,000 ms` static).

### 3.2 Latency & Responsiveness
- **Zero-wait speculative wake + deferred verification:** Push refresh events (`DisplayManager.EVENT_TYPE_DISPLAY_REFRESH_RATE`) and VRR/GPU touch edges boost immediately on frame 1 without waiting on `power.dumpAsync()`, then verify real touch input `65 ms` later (`SPECULATIVE_VERIFY_DELAY_MS`) and cool down on confirmed non-touch blips.
- **Rapid repeat-swipe recovery (`ParkedGpu`):** Arms a low-GPU baseline at `80 ms` post-release and triggers on rising edges (`< 0.03` → `>= 0.14`) once the `180 ms` decay grace passes, catching fast second swipes before ColorOS enters `TouchIdle`.
- **Smooth fling coasting & foreground thread scheduling:** Single `THREAD_PRIORITY_DEFAULT` `HandlerThread` avoids background-cgroup scheduling lag (`50–150 ms` on cold touch); Precision mode aligns deadlines to kernel `mLastUserActivityTime(excludingAttention)` and permits bounded GPU fling coasting (`MAX_FLING_COAST_MS`) so inertial scrolls stay at peak rate.

### 3.3 Reliability & Stuck-165Hz Prevention
- **Process-lifetime single-token ownership (`DisplayOwner` + `DisplayVote` + `OplusRateBridge`):** One `IBinder` token survives engine restarts and is shared across `MonitorService` (`releaseEpoch` odd/even tracking). Each vote stays pinned to its original Binder route (`tx 16` or `tx 13`) until ColorOS confirms release. `OplusRateBridge.classifyException()` cleanly separates explicit refusals (`SecurityException`, `IllegalArgumentException`, `UnsupportedOperationException`, `BadParcelableException` → `RESULT_REFUSED`, latching fallback to `tx 13`) from uncertain transport errors (`RESULT_IPC_ERROR` + `cachedService` invalidation on truncated replies) so an uncertain vote triggers same-route cleanup rather than opening a second vote.
- **Guaranteed release & tile recovery (`retryReleaseRunnable` + `TileRecovery` + `LtpoTileService`):** Unconfirmed releases block further boosts, retry with linear backoff (`500 ms × attempt`), mark overlapping monitor intervals `UNKNOWN_MODE`, and allow 1-tap retry directly from the Quick Settings tile without flipping the user's Master preference. `LtpoTileService` checks `!svc.isStopping()` so toggling during shutdown never races a stopping service, and `START_ENABLED` recovers cleanly without wiping Master ON.
- **Foreground lifecycle & bridge hygiene:** `ForegroundTracker` and `PaymentTracker` handle `ACTIVITY_DESTROYED` alongside `ACTIVITY_STOPPED` to prevent stale visibility entries; 60 s failure cooldowns on `OplusVrrBridge` and `OplusOifaceBridge` discard stale `sawTouchIdle` across VRR outages; `PowerProbeHealth` enforces 5-error → 30 s cooldown + denial latching; `PowerDumpParser.valueAt()` rejects expired/future Precision timestamps.

### 3.4 Battery Monitor & SQLite Hardening
- **Observer parity & strict interval quality (`MonitorService` + `MonitorStats`):** Independent `specialUse` service runs identically across Stock, 144 Hz, and 165 Hz with zero alarms, zero wake locks, and zero screen-off timers. Discards charging boundaries, process restarts, clock jumps, counter resets, `brightnessMax` scale changes, and uncertain-release epochs (`releaseEpoch`). Includes defensive `FrameMetrics` histogram merge parsing, finite rate/bar-fraction guards, and `peak_hz <= 0` delay-filter preservation for `UNKNOWN` excluded intervals.
- **Off-UI SQLite, safe CSV export & reliable trial accounting (`MonitorStore` + `TrialSave` + `MotionFrameWindow`):** Single-worker serialized SQLite operations (`monitor.db`, schema v2, 90-day retention), RFC 4180 CSV escaping with spreadsheet formula neutralization (`MonitorStats.escapeCsvCell`), commit-verified Still display test acknowledgments (`TrialSave`), and intended-VSync scroll-burst frame attribution (`MotionFrameWindow`, `-32 ms` / `+125 ms`, 8-burst history).
- **D2D privacy lock:** `res/xml/data_extraction_rules.xml` prevents `monitor.db` from leaking via Android 12–17 device transfers.

### 3.5 Banking, Privacy & Build Security Hardening
- **`AndroidManifest.xml` (`v2.5.3`, `versionCode="11"`):** Replaced `QUERY_ALL_PACKAGES` with scoped `<queries>` (`ACTION_MAIN` + `CATEGORY_LAUNCHER`), attached `android:dataExtractionRules="@xml/data_extraction_rules"` alongside `android:allowBackup="false"`, referenced `@string/app_name`, and verified zero `INTERNET` and zero `BIND_ACCESSIBILITY_SERVICE`.
- **Expanded UPI/banking & NPCI class protection:** `Prefs.isPaymentComponent(pkg, cls)` guards `org.npci.upi.`, `com.whatsapp.payments.`, and `indiaupi` activities alongside 80+ Indian/global banking, UPI, brokerage, and identity packages inside split-screen-aware `PaymentTracker`.
- **`build.sh` hardening:** Signing passwords are exported and passed via `keytool -storepass:env KS_PASS -keypass:env KEY_PASS` and `apksigner sign --ks-pass env:KS_PASS --key-pass env:KEY_PASS` (never exposing secrets in `/proc/<pid>/cmdline` / `ps`), SDK/build-tools discovery pipelines are guarded with `|| true` for clean `set -euo pipefail` diagnostics, and packaging dynamically packs all `"$DEX"/classes*.dex` with 100% Termux ARM64 + Linux CI compatibility.

---

## 4. Eight Ready-to-Run On-Device ADB Diagnostic Experiments (`CPH2745`)

Set your target ADB device once (works for USB or Termux Wireless ADB):

```bash
# USB ADB:
ADB="adb"
# Or Wireless ADB on-device (Termux):
# ADB="adb -s $(adb devices | awk '/127\.0\.0\.1:.*device$/{print $1; exit}')"
```

---

### Experiment 1: `EVENT_TYPE_DISPLAY_REFRESH_RATE` Push Verification

**Goal:** Verify whether ColorOS 17 pushes `DisplayManager.EVENT_TYPE_DISPLAY_REFRESH_RATE` callbacks on `60 → 120 Hz` render-rate touch wakes while `PARKED_LTPO` (not just on `120 ↔ 165 Hz` physical mode switches).

```bash
$ADB shell '
echo "=== BEFORE (parked static 5s, do NOT touch screen) ==="
dumpsys activity service com.ltpo165.app/.LtpoEngineService | grep -E "state=|displayListener=|pushEvents=|lastTrigger="
sleep 6
echo "=== AFTER 6s STATIC (check VRR dropped to 60_120) ==="
service call oplus_vrr_service 69
dumpsys activity service com.ltpo165.app/.LtpoEngineService | grep -E "state=|displayListener=|pushEvents=|lastTrigger="
echo ">>> NOW TAP ONCE ON SCREEN (you have 3 seconds) <<<"
sleep 3
echo "=== AFTER SINGLE TAP ==="
service call oplus_vrr_service 69
dumpsys activity service com.ltpo165.app/.LtpoEngineService | grep -E "state=|displayListener=|pushEvents=|lastTrigger="
dumpsys activity service com.ltpo165.app/.LtpoEngineService | grep -A 10 "recentTransitions:"
'
```

**Decision Rule:**
- **If `pushEvents` increments on every `60 → 120 Hz` tap** (and `recentTransitions` shows wake within `< 20 ms` of touch): Android 16 push delivery is firing reliably on ColorOS VRR transitions → deep parked fallback polling (`POLL_VRR_SLOW_MS` / `POLL_VRR_DEEP_MS`) can safely be stretched to `250–500 ms` in a follow-up PR to cut parked wakeups further.
- **If `pushEvents` stays flat on `60 → 120 Hz` taps** (only incrementing on `120 ↔ 165 Hz` mode switches): ColorOS only notifies `DisplayManager` on physical `Display.Mode` changes → keep adaptive `OplusVrrBridge` polling (`40–160 ms`) as the primary zero-ADB wake detector.

---

### Experiment 2: Decoding `oplus_vrr_service` `tx 69` `reason` Codes

**Goal:** Map integer `reason` codes in `<reason>_<renderHz>_<modeHz>` across static idle, touch, scrolling, 60 fps video, camera, and low brightness.

```bash
$ADB shell '
echo "=== OPLUS VRR SERVICE DUMP (reason legend / policy) ==="
dumpsys oplus_vrr_service 2>/dev/null | grep -iE "reason|scene|idle|touch|video|camera|low|refresh" | head -n 40
echo "=== 15-SECOND LIVE SAMPLER (0-4s static, 5-8s scroll, 9-12s video/camera, 13-15s static) ==="
for i in $(seq 1 50); do
  ts=$(date +%H:%M:%S.%3N 2>/dev/null || date +%H:%M:%S)
  raw=$(service call oplus_vrr_service 69 | tr -d "\n" | sed -n "s/.*\x27\(.*\)\x27.*/\1/p" | tr -d ".")
  echo "$ts  $raw"
  sleep 0.3
done
'
```

**Decision Rule:**
- **If distinct `reason` integers cleanly separate `TouchIdle` from `Video` / `60Hz-App` / `Camera`:** LTPO 165 can branch directly on `vrrSnap.reason` (zero extra IPC!) to skip GPU/Power probes during video and catch instant idle transitions.
- **If `reason` remains generic (e.g., `21` across both static idle and 60 fps video):** Keep the multi-signal VRR + `OplusOifaceBridge` + `AudioPlaybackCallback` + `CameraManager.AvailabilityCallback` pipeline.

---

### Experiment 3: `sys_dynamic_frame_config.xml` 120 fps vs 165 fps Animation Ceiling Measurement

**Goal:** Inspect ColorOS's dynamic frame-rate config and measure real rendered frame deltas (`~6.06 ms` = 165 fps vs `~8.33 ms` = 120 fps ceiling) in Launcher, Chrome, Settings, and `MotionActivity`.

```bash
# Step A: Inspect firmware dynamic-frame & refresh-rate XML configs
$ADB shell '
ls -la /my_product/vendor/etc/*frame* /my_product/vendor/etc/*adfr* /my_product/etc/*refresh* /odm/etc/*vrr* 2>/dev/null
echo "=== sys_dynamic_frame_config.xml (first 50 matching lines) ==="
grep -inE "165|144|120|max|anim|launcher|scroll|fling|default" /my_product/vendor/etc/sys_dynamic_frame_config.xml 2>/dev/null | head -n 50
'

# Step B: Measure actual frame intervals while scrolling a target package (replace PKG as needed)
PKG="com.ltpo165.app" # Also test: com.android.launcher, com.android.chrome, com.android.settings
$ADB shell "dumpsys gfxinfo $PKG reset >/dev/null"
echo ">>> Scroll continuously inside $PKG for 4 seconds while 165 Hz boost is active <<<"
sleep 5
$ADB shell "
dumpsys SurfaceFlinger | grep -E 'activeMode=|renderRate=' | head -n 4
service call oplus_vrr_service 69
dumpsys gfxinfo $PKG framestats | awk -F, '
  /^0,/ && NF>=14 {
    if (prev > 0) {
      dt = (\$2 - prev) / 1000000.0;
      if (dt > 2.0 && dt < 50.0) {
        n++;
        sum += dt;
        if (dt <= 7.0) c165++;
        else if (dt <= 9.5) c120++;
        else cOther++;
      }
    }
    prev = \$2;
  }
  END {
    if (n > 0) printf \"frames=%d avg_dt=%.2fms (<=7ms/165fps: %d, 7-9.5ms/120fps: %d, >9.5ms: %d)\\n\", n, sum/n, c165, c120, cOther;
    else print \"No framestats captured — ensure app window was scrolled.\";
  }
'
"
```

**Decision Rule:**
- **If `<=7ms/165fps` dominates (`avg_dt ≈ 6.06–6.5 ms`):** The target app truly renders at 165 fps under `tx 16` — full 165 Hz visual benefit confirmed.
- **If `7-9.5ms/120fps` dominates (`avg_dt ≈ 8.33 ms`) while `modeHz = 165`:** ColorOS `sys_dynamic_frame_config.xml` (or the app's own frame-rate cap) is clamping rendering to 120 fps despite 165 Hz scanout — consider excluding that app (or switching to 144 Hz) to avoid 1.375× cadence mismatch and wasted 1363.2 MHz DSI clock power.

---

### Experiment 4: `PRIORITY_THERMAL = 80` vs Android Thermal Status & Headroom Mapping

**Goal:** Determine at what exact Android `PowerManager` thermal status (`0=NONE`, `1=LIGHT`, `2=MODERATE`, `3=SEVERE`) and battery/skin temperature ColorOS posts `PRIORITY_THERMAL = 80` inside `oplusscreenmode`.

```bash
$ADB shell '
echo "=== ANDROID THERMAL SERVICE ==="
dumpsys thermalservice | grep -E "Thermal Status:|Temperature\{|Current Status|mStatus=" | head -n 25
echo "=== BATTERY TEMP (tenths C) ==="
dumpsys battery | grep -E "temperature:|level:|voltage:"
echo "=== OPLUSSCREENMODE VOTES & THERMAL ==="
dumpsys oplusscreenmode | grep -iE "mCurrentPickRate=|PRIORITY_|thermal|temp|limit|ps140|memc" | head -n 25
'
```
*(Run once cool at idle, and once during natural warm usage such as outdoor 5G/navigation or gaming — never deliberately overheat the device.)*

**Decision Rule:**
- **If ColorOS posts `PRIORITY_THERMAL (80)` already at `Thermal Status: 2 (MODERATE)`:** Implement the Section 5.3 roadmap enhancement to step down from `tx 16 (140)` → `tx 13 (70)` at `MODERATE`, letting ColorOS's thermal governor (`80`) win automatically while keeping full boost release at `SEVERE (3)`.
- **If ColorOS only posts `PRIORITY_THERMAL (80)` at `Thermal Status: 3 (SEVERE)`:** Existing `ThermalGuard` (`>= THERMAL_STATUS_SEVERE`) already aligns cleanly with OEM thermal arbitration.

---

### Experiment 5: Dual-Cell `charge_counter` (1S vs 2S) & `voltage_now` Fuel-Gauge Check

**Goal:** Verify whether `BATTERY_PROPERTY_CHARGE_COUNTER` reports 1S-equivalent (~7,300 mAh) or 2S series (~3,650 mAh), check `ENERGY_COUNTER` availability, measure gauge step quantization, and inspect `voltage_now`.

```bash
$ADB shell '
echo "=== DUMPSYS BATTERY ==="
dumpsys battery
echo "=== SYSFS POWER_SUPPLY (if SELinux permits shell read) ==="
for f in capacity charge_counter charge_full charge_full_design voltage_now current_now temp technology; do
  p="/sys/class/power_supply/battery/$f"
  [ -r "$p" ] && echo "$f=$(cat "$p")"
done
echo "=== 60-SECOND QUANTIZATION & VOLTAGE CHECK (unplugged, screen on) ==="
for i in $(seq 1 13); do
  cc=$(dumpsys battery | awk "/Charge counter:/{print \$3}")
  mv=$(dumpsys battery | awk "/voltage:/{print \$2; exit}")
  lvl=$(dumpsys battery | awk "/level:/{print \$2}")
  echo "t=$(( (i-1)*5 ))s  level=${lvl}%  charge_counter=${cc} uAh  voltage=${mv} mV"
  [ "$i" -lt 13 ] && sleep 5
done
'
```

**Decision Rule:**
- **If `charge_counter` at ~100% is ~3,400,000–3,750,000 µAh and `voltage` is ~8,500–8,950 mV:** The fuel gauge reports **2S series pack** charge (`1 mAh ≈ 7.7 mWh`). All LTPO 165 `mAh/h` ratios (`(B - A) / A`) remain completely valid, and multiplying by `(voltage_start + voltage_end)/2` in Schema v3 gives true `mWh/h`!
- **If `charge_counter` is ~7,000,000–7,300,000 µAh and `voltage` is ~4,200–4,450 mV:** The fuel gauge reports **1S-equivalent** charge (`1 mAh ≈ 3.85 mWh`).
- **If `charge_counter` only steps in large quanta (e.g., ≥10,000 µAh per jump):** Run ≥6–10 alternating repeats of the 60 s Still display test (or focus conclusions on multi-hour everyday intervals) so quantization noise averages out.

---

### Experiment 6: `dumpsys display` Actual Brightness / Nits vs `Settings.System` Under Auto-Brightness

**Goal:** Measure how closely `Settings.System.SCREEN_BRIGHTNESS` (readable without `MANAGE_DISPLAYS`) tracks actual panel luminance in `dumpsys display` and `oplus-adfr2minfps` under both **Manual** and **Auto-Brightness** across dark (<20 nits), dim (~40–60 nits), and bright (>150 nits) lighting.

```bash
$ADB shell '
echo "settings_mode=$(settings get system screen_brightness_mode) (0=manual, 1=auto)"
echo "settings_brightness=$(settings get system screen_brightness)"
echo "=== DUMPSYS DISPLAY BRIGHTNESS & NITS ==="
dumpsys display | grep -iE "mBrightness=|mScreenBrightness|mTemporaryBrightness|nits|actual|lux|DisplayPowerController|mCurrentBrightness" | head -n 25
echo "=== RECENT OPLUS ADFR MINFPS (check mRgbInfo & luminance cutoff) ==="
logcat -b all -d | grep -E "oplus-adfr2minfps: calculateMinfps|setAdfr2minfpsQsyncMode" | tail -n 10
'
```
*(Run this snippet 3 times with Auto-Brightness ON: in a dark room, dim indoor room, and bright light — then once in Manual mode at the slider position where `calculateMinfps` transitions across its 50-nit boundary.)*

**Decision Rule:**
- **If `settings_brightness` moves monotonically with `dumpsys display` nits in Auto-Brightness:** `Low light guard` works reliably in Auto-Brightness too; record the exact raw integer at ~50 nits to calibrate `lowBrightThreshold` (`cutoff = (max * threshold + 127) / 255`).
- **If `settings_brightness` stays static while `dumpsys display` nits drop below 50 nits under Auto-Brightness:** `Settings.System` only exposes user bias in Auto mode → recommend Manual brightness (or `Match conditions → Manual`) for dim-light guard precision and controlled battery comparisons.

---

### Experiment 7: `dumpsys power --proto` vs Text Dump Latency & Soft-Keyboard Typing Check

**Goal:** Benchmark `dumpsys power` text vs `--proto` size/latency for future `PowerActivityProbe` optimization, AND verify `mLastUserActivityTime(excludingAttention)` updates cleanly during continuous soft-keyboard typing.

```bash
# Part A: Text vs Proto dump size & latency benchmark (5 runs each)
$ADB shell '
for mode in text proto; do
  flag=""; [ "$mode" = "proto" ] && flag="--proto"
  for run in 1 2 3 4 5; do
    t0=$(date +%s%3N)
    sz=$(dumpsys power $flag | wc -c)
    t1=$(date +%s%3N)
    echo "mode=$mode run=$run bytes=$sz latency_ms=$((t1 - t0))"
  done
done
'

# Part B: Soft-keyboard typing freshness check (open any text box and type continuously for 8s)
$ADB shell '
echo ">>> Open any text field and type continuously on the keyboard for 8 seconds <<<"
for i in $(seq 1 20); do
  ime=$(dumpsys input_method | grep -E "mInputShown=" | head -n 1 | tr -d " ")
  act=$(dumpsys power | grep -E "mLastUserActivityTime\(excludingAttention\)=" | head -n 1 | sed "s/^[[:space:]]*//")
  echo "tick=$i  $ime  $act"
  sleep 0.4
done
'
```

**Decision Rule:**
- **If `--proto` is ≥2× faster and ≥3× smaller than text dump:** Worth prototyping a zero-allocation protobuf wire-format scanner in `PowerActivityProbe` to cut Precision Mode CPU cost and `system_server` dump lock hold time.
- **If typing lags `mLastUserActivityTime` by >`150 ms` during continuous typing:** Measure the exact AOSP/ColorOS `USER_ACTIVITY_THROTTLE` quantum observed in `(X ms ago)` and raise `INPUT_THROTTLE_SLACK_MS` above that quantum so 165 Hz never drops mid-sentence.

---

### Experiment 8: `dumpsys media.camera` Physical & Logical Camera ID Baseline Check

**Goal:** Enumerate all camera IDs on `CPH2745` at rest vs during active camera/QR/video-call use so `CameraManager.AvailabilityCallback` never latches permanently on a virtual or statically-unavailable ID.

```bash
$ADB shell '
echo "=== CAMERA BASELINE (close all camera apps first) ==="
dumpsys media.camera | grep -iE "Number of camera devices|Camera [0-9]|Device [0-9]|Active Camera Clients|Package name|is open|Unavailable|Logical|Physical" | head -n 45
echo ">>> NOW OPEN STOCK CAMERA (or GPay QR scanner) WITHIN 4 SECONDS <<<"
sleep 5
echo "=== CAMERA ACTIVE ==="
dumpsys media.camera | grep -iE "Active Camera Clients|Client|Package name|Device [0-9]|Camera [0-9]" | head -n 35
'
```

**Decision Rule:**
- **If `Active Camera Clients` is empty at rest and every `CameraManager` ID starts available, toggling unavailable only when a real client opens:** Standard `onCameraUnavailable` / `onCameraAvailable` active-ID set tracking is 100% clean.
- **If any auxiliary/logical ID reports unavailable at rest (e.g., face-unlock IR/vendor helper or virtual bokeh stream):** Seed/filter initial registration callbacks so statically-unavailable IDs at registration time cannot falsely pin `Skip camera` active.

---

## 5. Future Roadmap Ideas (Evidence-Gated)

Each item below is intentionally deferred until on-device telemetry from v2.5.3 and Section 4's experiments confirms net value:

### 5.1 Voltage-Weighted `mWh/h` Telemetry (`monitor.db` Schema v3)
- **Motivation:** Eliminates the ~10–22% SoC voltage-sag bias on the OnePlus 15's dual-cell 7,300 mAh Si/C battery (Section 1.7) and makes 1S vs. 2S fuel-gauge scaling transparent (Experiment 5).
- **Zero-cost data source:** `MonitorService.read()` already reads the sticky `ACTION_BATTERY_CHANGED` intent (`EXTRA_PLUGGED`, `EXTRA_TEMPERATURE`). Adding `info.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)` incurs **zero additional IPC**.
- **Schema v3 migration:** Add `voltage_start_mv INTEGER` and `voltage_end_mv INTEGER` to `intervals` (preserving v1/v2 rows with `NULL` voltages). Compute interval energy via trapezoidal integration:
  - `drain_mwh = (drain_uah / 1000.0) * ((voltage_start_mv + voltage_end_mv) / 2000.0)`
  - Report both `mWh/h` (primary physics-accurate power metric) and `mAh/h` (backward-compatible metric).

### 5.2 Cluster-Robust 95% Confidence Intervals & Automated ABBA Weekday Pairing
- **Motivation:** Consecutive 5-minute intervals within the same browsing/video session are strongly autocorrelated; pooled point deltas (`100 * (B - A) / A`) can fluctuate ±5–10% from a single high-5G commute day.
- **Design:** Aggregate valid intervals into daily/session clusters, support explicit weekday pairing across the 4-week `ABBA` / `BAAB` protocol from [docs/evaluation.md](evaluation.md), and compute a cluster-robust **95% confidence interval** (delta-method or block bootstrap over days). Automatically badge differences as **Inconclusive** whenever the 95% CI spans `0%`.

### 5.3 Cooperative `MODERATE` Thermal Step-Down (`tx 16 → tx 13`)
- **Motivation:** Gated on **Experiment 4**. If ColorOS posts `PRIORITY_THERMAL = 80` during `THERMAL_STATUS_MODERATE (2)`, holding `tx 16` (`140`) overrides ColorOS's thermal cap until `SEVERE (3)`.
- **Design:** Add a middle thermal tier in `ThermalGuard` / `DisplayVote`: at `THERMAL_STATUS_MODERATE`, cleanly release `tx 16 (140)` and re-acquire via `tx 13 (70)`. Whenever ColorOS is thermally happy, 165 Hz still works; the instant ColorOS raises `PRIORITY_THERMAL (80)`, hardware thermal throttling wins automatically without fighting the OEM daemon. At `THERMAL_STATUS_SEVERE (3)`, release all votes as today.

### 5.4 Optional Low-Battery (`< 15%`) Auto-Park Guard
- **Motivation:** Users who leave Android Battery Saver OFF until 5–10% may still want LTPO 165 to automatically step back to stock 1–120 Hz below 15% battery.
- **Design:** Strictly opt-in toggle (OFF by default), driven solely by Android's `ACTION_BATTERY_LOW` / `ACTION_BATTERY_OKAY` broadcasts (or `MonitorService`'s existing boundary readings) — **zero polling wakeups** and instant return to stock LTPO when battery drops below the low threshold.
