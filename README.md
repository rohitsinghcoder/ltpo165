# LTPO 165

[![Build & Sign APK](https://github.com/rohitsinghcoder/ltpo165/actions/workflows/build-apk.yml/badge.svg)](https://github.com/rohitsinghcoder/ltpo165/actions/workflows/build-apk.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

**True 165 Hz UI fluidity + 1 Hz LTPO idle battery savings on OnePlus 15 (ColorOS 17) — zero root, zero Accessibility, zero Overlay required, 100% Google Pay / UPI / Banking safe.**

---

## Why LTPO 165 Exists

On the OnePlus 15 (BOE X3 panel), the `165 Hz` and `144 Hz` display timings run in a higher MIPI DSI clock domain (`1363.2 MHz`) that omits `1 Hz` ADFR tables in the kernel devicetree. As a result, locking 165 Hz via per-app tools (or even OnePlus's native 165 Hz whitelist) floors at **33 Hz** (ColorOS 17) or **55 Hz** (ColorOS 16) instead of **1 Hz**.

**LTPO 165 v2.2** solves this rootlessly without triggering banking/UPI security blocks:
- **Zero AccessibilityService** — not even declared in the manifest (avoids Google Pay India's reboot-latched accessibility block).
- **Zero Overlay required** — avoids Play Integrity `UNKNOWN_OVERLAYS` and `FLAG_WINDOW_IS_PARTIALLY_OBSCURED` regressions (floating pill is strictly opt-in, OFF by default, and auto-hidden on banking/UPI apps including split-screen/Flexible Window).
- **Instant zero-lag wake (`DisplayManager.EVENT_TYPE_DISPLAY_REFRESH_RATE` + Speculative First-Frame Boost)** — registers Android 16/17's public zero-permission push refresh-rate listener (`< 3 ms` wake on ColorOS kernel touch `60 → 120 Hz`) + fast `40 ms` post-release GPU re-touch detection, calling `holdDisplayRate(165)` immediately before verifying `PowerManagerService` / `UsageEvents` asynchronously 65 ms later.
- **Priority 140 zero-drop display bridge (`oplusscreenmode` `tx 16`)** — uses `enterPSModeOnRateWithToken` (`PRIORITY_RATING_MODE = 140`, linked to process death, automatic `tx 13` fallback) so ColorOS launcher & app-switch boosts (`85`/`90`) never stomp 165 Hz down to 120 Hz mid-transition, paired with explicit lockscreen/FOD (`130`), Battery Saver, and thermal (`THERMAL_STATUS_SEVERE`) safety guards.
- **Smooth inertial fling coasting + zero Choreographer loop** — combines ColorOS `oplus_vrr_service` (`tx 69`, `<reason>_<renderHz>_<modeHz>`) and `oplusoiface` GPU load (`tx 863`) so long inertial flings never drop to 120 Hz mid-scroll, while fullscreen landscape video (`isLandscape && isMusicActive`) stays at stock 24/30/60 Hz.
- **Optional Precision Mode (one-time ADB `DUMP`, Wavelet pattern)** — reads kernel `PowerManagerService` `mLastUserActivityTime(excludingAttention)` via zero-allocation `dumpAsync` + `Os.poll`/`Os.read` for exact tap/scroll/continuous-drag & dim-screen timing (persists after turning Developer Options completely OFF).
- **8–10 hr daily battery optimization** — 0 wakeups on screen OFF, lockscreen, Battery Saver, Master OFF (`stopSelf()`), or `DIM_GUARD`; GPU-gated idle probing (~90% fewer idle `system_server` dumps); incremental `UsageStats`; `D8 --release` DEX output.

> **Low-brightness OLED note:** Below ~50 nits (~45–50% on Android's logarithmic slider), stock ColorOS 17 intentionally clamps dark-gray screens to `30 Hz` / `120 Hz` (`10 Hz` on light screens ≤20 nits) to prevent OLED dark-gray flicker. Above 50 nits, both light and dark UIs drop to `1 Hz`.

## Features

- **Dark, Light & System themes** with custom native UI, Ribbon hero card, Motion test, App rules, and searchable App picker
- **1-tap Master Toggle & Quick Settings Tile** (with in-app tile installer)
- **All Apps (System-Wide)** with **Excluded Apps (Skip List)**, or **Selected Apps Only** (optional Usage Access)
- **165 Hz / 144 Hz** peak selector + configurable idle timeout (`1s`–`5s`)
- **Hold Peak in Games**, **Skip Camera**, **Low Light Guard**, and built-in **Banking/UPI Auto-Yield** (Google Pay, PhonePe, Paytm, Axis, HDFC, SBI, ICICI, Kotak, etc.)

## Build & Install

Works natively in **Termux (ARM64)** and on **Linux x86_64** with zero Gradle overhead (~3s build):

```bash
bash test.sh
bash build.sh
adb install -r build/LTPO165-*.apk
```

### Optional Precision Mode (One-Time ADB Grant)
ColorOS VRR mode works out of the box with zero ADB setup. For continuous hold-and-drag and low-light touch precision:
1. Temporarily enable **Disable system optimisation** (renamed from *Disable permission monitoring* on ColorOS 16/17 — switch device language to English if hidden) in Developer Options.
2. Run once:
   ```bash
   adb shell pm grant com.ltpo165.app android.permission.DUMP
   ```
3. Turn **Disable system optimisation**, Wireless Debugging, and Developer Options back **OFF** (required by banking apps like Axis Bank) — the `DUMP` grant persists across reboots.

### Live Diagnostics (ADB)
```bash
adb shell dumpsys activity service com.ltpo165.app/.LtpoEngineService
```

## Documentation & License

- [INTENT.md](INTENT.md) — User intent, kernel/hardware proof, banking safety research, and architecture principles.
- [AGENTS.md](AGENTS.md) — Complete developer/agent runbook, architecture map, Termux/CI build setup, and ADB telemetry commands.
- [LICENSE](LICENSE) — MIT License.
