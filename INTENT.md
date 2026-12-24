# LTPO 165 — User Intent, Research Findings & Architecture Principles

This document records the owner's original intent, verified kernel/hardware/banking findings, and engineering principles so any contributor or AI agent understands *why* LTPO 165 is built the way it is.

---

## 1. Original User Goal

The owner runs a **OnePlus 15 (`CPH2745`, ColorOS 17 / Android 17)** for **8–10 hours daily** and uses **Google Pay India, Axis Bank, and other UPI/banking apps**.

- They tried `165 Armer` (`tryptz/Force165hz-Oneplus-15-NoRoot`), which let 144 Hz drop to 1 Hz (by parking to 120 Hz) but refused to drop 165 Hz to 1 Hz (resting at 33 Hz on ColorOS 17 / 55 Hz on ColorOS 16, or 165 Hz on dim dark screens).
- Seeing the OnePlus 16 run UI at 165 Hz with 1 Hz LTPO, they wanted:
  1. **165 Hz UI fluidity while interacting + true 1 Hz LTPO battery saving while static** on OnePlus 15 without root.
  2. **Zero banking/UPI friction** (never triggering Google Pay India's *"Payments blocked for safety"* or Axis Bank / Play Integrity warnings).
  3. **Maximum battery/CPU efficiency** suitable for an 8–10 hr/day daily driver with an instant Master ON/OFF + Quick Settings kill-switch.
  4. **Clean, modern native UI** (Dark, Light, and System themes — designed by Codex on `ui/refresh` and unified onto `main`).
  5. **Open-source (MIT) with automated CI/CD APK signing** sharing the exact same signing key locally and in GitHub Actions.

---

## 2. Historical observations from earlier builds

These notes preserve earlier experiments, including timings and hypotheses about third-party payment checks. They are specific to their original setup. See the [evaluation plan](docs/evaluation.md) for current evidence, remaining uncertainty and validation steps. No payment outcome, timing or physical idle rate is guaranteed.

### Display Hardware & Kernel (OnePlus 15 BOE X3 vs OnePlus 16 BOE X4)
- Verified from OnePlus 15's official kernel devicetree (`OnePlusOSS/android_kernel_modules_and_devicetree_oneplus_sm8850`, panels `AD296`/`AA601`) and live `/my_product/vendor/etc/multimedia_display_adfr2minfps_config.xml`:
  - `60 / 90 / 120 Hz` timings run at **1112.6 MHz** DSI clock and define full ADFR tables down to **`1 Hz`**.
  - `144 / 165 Hz` timings jump to **1363.2 MHz** DSI clock and omit `oplus,adfr-min-fps-mapping-table` completely (165 Hz hard-floors at `33 Hz` above 50 nits and `165 Hz` on dark gray ≤50 nits).
  - OnePlus 16 achieves native 1–165 Hz via upgraded BOE X4 backplane + Display P4 chip.
- **Rootless solution verified live on ColorOS 17 (`CPH2745_17.0.2.301`):**
  - `oplusscreenmode` `tx 13` (`requestRefreshRateWithToken(true, 7, token)`) boosts the entire display to **165 Hz** in **~22–35 ms** (even with ColorOS Display Settings on High/Auto).
  - Releasing (`false, 0, token`) drops Qualcomm SDM / `oplus-adfr2minfps` straight to **`mMinfps = 1 Hz` in ~15–38 ms** (zero visual flicker reported by the owner).
  - Note: Below ~50 nits (~45–50% on Android's logarithmic slider), stock ColorOS 17 intentionally clamps dark-gray screens (`mRgbInfo=1`) to 30/120 Hz (10 Hz on light UI ≤20 nits) to prevent low-nit OLED flicker.

### Banking Safety & Interaction Detection Findings (v1 → v2 Evolution)
- **v1 (`AccessibilityService`):** Triggered Google Pay India's server-side reboot-latched *"Payments blocked for safety"* screen (`UNKNOWN_CONTROLLING`/`CAPTURING` in Play Integrity). **Permanently removed in v2.0.**
- **Hidden `1×1` `SYSTEM_ALERT_WINDOW` overlay:** Avoided as core touch sensor because granting `SYSTEM_ALERT_WINDOW` to a running sideloaded app emits `UNKNOWN_OVERLAYS` in Play Integrity and risks `FLAG_WINDOW_IS_PARTIALLY_OBSCURED` in browsers/banking apps. Floating pill is strictly opt-in, OFF by default, and requires Usage Access so it auto-hides over all banking/UPI apps.
- **Background `Choreographer` loop:** Empirically measured live on ColorOS 17 — delivers synthetic `120.2 Hz` / `165.6 Hz` even on completely static screens at `mMinfps = 1/30 Hz`. **Removed in v2.0.**
- **Final v2.0 Engine:**
  - Zero-permission **`oplus_vrr_service` (`tx 69`, `getRefreshRateInfo()`)** detects ColorOS `TouchIdle` (`renderHz <= 65 Hz`) and instant kernel touch-wakes (`60 → 120 Hz`), paired with `oplusoiface` GPU load (`tx 863`).
  - Optional **Precision Mode** (one-time `adb shell pm grant com.ltpo165.app android.permission.DUMP`, same clean pattern as Wavelet — 0 A11y, 0 Overlay, persists with Developer Options OFF) reads `PowerManagerService.mLastUserActivityTime(excludingAttention)` via zero-allocation `dumpAsync` + `Os.poll` for exact continuous hold-and-drag and low-light touch detection.

---

## 3. Non-Negotiable Principles

1. **Zero Accessibility, Zero Mandatory Overlay** — banking/UPI apps must always work cleanly.
2. **Ultra-low daily battery overhead** — 0 wakeups when screen OFF / Master OFF / `DIM_GUARD`, deadline-driven Precision boost, adaptive static backoff, zero hot-path GC churn.
3. **Never strand 165 Hz** — `rateLock` + `destroyed` guard + `pendingRelease` retry + `token.linkToDeath`.
4. **Zero-bloat native Android app** — fast 3-second Termux + GitHub Actions build with shared signing key.
5. **Preserve both Dark and Light (plus System) themes** and clean native UI polish.
