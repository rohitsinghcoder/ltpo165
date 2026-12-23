# LTPO 165 — User Intent, Research Findings & Product Vision

This document captures the original intent, hardware/software findings, and design goals behind **LTPO 165** so any human or AI agent picking up this repo understands *why* every engineering decision was made and what to build next.

---

## 1. Original User Goal

The owner uses a **OnePlus 15 (`CPH2745`, ColorOS 17 / Android 17)** with a 165 Hz BOE X3 LTPO panel.

- They previously tried **`165 Armer`** (`tryptz/Force165hz-Oneplus-15-NoRoot`), which unlocks 165 Hz across UI/apps without root.
- **The dealbreaker with `165 Armer`:**
  - Selecting **144 Hz** allowed LTPO to drop to **1 Hz** when static (via `165 Armer`'s idle "parking" workaround).
  - Selecting **165 Hz** gave awesome UI fluidity, **but refused to drop to 1 Hz** when static (resting at 33 Hz on ColorOS 17 / 55 Hz on ColorOS 16, or 165 Hz on dim dark screens), draining battery unnecessarily on static screens.
- Seeing that the **OnePlus 16** (185 Hz max) runs everyday UI at **165 Hz with 1 Hz LTPO**, the owner wanted to know:
  1. Is the OnePlus 15's 165 Hz + 1 Hz LTPO limitation hardware or software?
  2. Can we achieve **165 Hz UI fluidity when interacting + true 1 Hz LTPO battery saving when static** on the OnePlus 15 without root?
  3. Can we control it cleanly with an **instant kill-switch** (master toggle + Quick Settings tile) and iterate on the UI/UX?

---

## 2. Ground-Truth Technical Findings (Verified on Kernel + Live Device)

All findings were verified directly against:
- OnePlus 15 official open-source kernel devicetree (`OnePlusOSS/android_kernel_modules_and_devicetree_oneplus_sm8850`, panels `AD296`/`AA601` BOE X3)
- Live dumps from the owner's `CPH2745` (`CPH2745_17.0.2.301(EX01)`, ColorOS 17 / Android 17): `/my_product/vendor/etc/multimedia_display_adfr2minfps_config.xml`, `/my_product/etc/oplus_vrr_config.json`, `/my_product/etc/refresh_rate_config.xml`
- Live Qualcomm SDM / `oplus-adfr2minfps` hardware logs via ADB

### Why Native 1 Hz *Inside* 165 Hz Mode Doesn't Exist on OnePlus 15
- **60 / 90 / 120 Hz** timings run at **1112.6 MHz** MIPI DSI clock and define full ADFR min-FPS tables down to **`1 Hz`**.
- **144 / 165 Hz** timings jump to a separate **1363.2 MHz** MIPI DSI clock and **omit `oplus,adfr-min-fps-mapping-table` completely**.
- On ColorOS 17, 165 Hz (`reserve_mode=165`) hard-floors at **33 Hz (`165 ÷ 5`)** above 50 nits and locks at **165 Hz** on dark/low-gray content at ≤50 nits. Even OnePlus's native 165 Hz whitelist (WhatsApp/X/IG) cannot drop to 1 Hz inside 165 Hz mode.
- The **OnePlus 16** achieves native 1–165 Hz UI via real hardware upgrades (BOE X4 panel with redesigned LTPO ultra-high-refresh driving circuit + Display P4 chip + triple-pass subpixel calibration), moving the game-only overdrive tier up to 185 Hz (`rateId=8`).

### How **LTPO 165** Solves It Rootlessly on OnePlus 15 (ColorOS 17)
- Instead of `requestGameRefreshRate(pkg, 7)` → `requestGameRefreshRate(pkg, 3)` (which `165 Armer` disabled for 165 Hz because `165 → 120` pinned at 120 Hz on older ColorOS 16 builds), **LTPO 165** uses:
  - Unguarded **`oplusscreenmode` transaction 13**: `requestRefreshRateWithToken(boolean enable, int rateId, IBinder token)` (`PRIORITY_MEMC`).
  - **On touch / scroll / window change:** `holdDisplayRate(7, token)` → boosts **entire display** (including Launcher, Notification Shade, Settings, and apps) to **165 Hz** in **~22 ms** — even while ColorOS Display Settings stays on **High / Auto** (no need to drop system settings to Standard 60 Hz!).
  - **After configurable idle timeout (default 1.5s–2.0s):** `releaseDisplayRate(token)` → exits 165 Hz mode cleanly into stock `1–120 Hz` ADFR, hitting **true `mMinfps = 1 Hz` in ~15–38 ms** (verified live in `oplus-adfr2minfps` / `SDM` logs AND Developer Options "Show refresh rate").
  - **Process-death safety:** `token` is linked to process death (`linkToDeath`) by `system_server`, so disabling, force-stopping, or uninstalling the app guarantees an immediate, clean return to stock ColorOS LTPO.
- **Verified visually by the owner:** Zero noticeable flicker during `165 Hz ↔ 1 Hz` transitions at normal usage.
- **Important OLED low-brightness note (stock ColorOS behavior, NOT an app bug):**
  - ColorOS 17's stock `multimedia_display_adfr2minfps_config.xml` clamps dark-gray screens (`mRgbInfo=1`) at low brightness (`≤30 nits`, which sits around ~45–50% on Android's logarithmic brightness slider!) to **120 Hz** (or **30 Hz** at 30–50 nits, **10 Hz** on light UI at ≤20 nits) to prevent low-nit OLED dark-gray flicker. Above 50 nits, both light and dark UIs drop straight to **1 Hz**.

---

## 3. Non-Negotiable Principles

Any future changes (especially UI/UX redesigns) MUST preserve these core guarantees:
1. **Zero-bloat, fast native Android app** — lightweight APK (~40–200 KB, fast local Termux build with `./build.sh` AND GitHub Actions CI). No heavy frameworks or unnecessary permissions.
2. **Instant kill-switch** — Master ON/OFF switch prominently at the top of the app + working **Quick Settings Tile** (`LtpoTileService`). Turning OFF must immediately release the token back to stock.
3. **Zero idle redraws** — The optional floating status pill MUST ONLY redraw when state changes (`165 Hz` ↔ `LTPO` ↔ `STOCK`). Never run a `Choreographer` loop or periodic timer when idle, or it will wake SurfaceFlinger and ruin 1 Hz LTPO.
4. **Instant touch latency without blocking touches** — Keep the `1×1` `(0,0)` `TYPE_ACCESSIBILITY_OVERLAY` with `FLAG_WATCH_OUTSIDE_TOUCH | FLAG_NOT_TOUCH_MODAL | FLAG_NOT_FOCUSABLE` (and **WITHOUT** `FLAG_NOT_TOUCHABLE` — removing `FLAG_NOT_TOUCHABLE` is required for Android's `InputDispatcher` to deliver `ACTION_OUTSIDE`, and `(0,0)` sits outside OnePlus 15's 176px physical rounded corner so it never steals touches).
5. **No root required** — Pure rootless userland app; works alongside stock ColorOS Display Settings.
6. **Same signing key everywhere** — Local builds (`~/.ltpo165/ltpo165.keystore`) and GitHub Actions CI (`KEYSTORE_BASE64` secret) share the exact same signing key so updates install seamlessly via `adb install -r` without wiping user preferences or resetting Accessibility permissions.

---

## 4. Next-Step Roadmap (Especially for UI/UX Polish Agents)

The owner specifically plans to bring in UI/UX-focused agents (e.g., GPT 6.3 Astra or other CLI tools) to elevate the interface from its v1.1 functional dark prototype into a **flagship-grade OnePlus / ColorOS / Nothing-inspired utility UI**:

- **UI/UX Upgrade Ideas:**
  - Polished visual hierarchy, custom vector icons, smooth micro-interactions, refined card spacing, typography, and real Material/OnePlus-inspired switches & segmented controls.
  - Real-time animated refresh-rate hero gauge/visualization (ONLY active while `MainActivity` is open in the foreground — never running in the background!).
  - Customizable floating pill (position: top-center / top-left / top-right / hidden, opacity, compact dot mode vs text pill).
  - App icons in the Excluded/Selected Apps list (loaded lazily/cached off the main thread) + category filter (Games / User Apps / System Apps).
  - Visual Low-Brightness Guard threshold slider showing approximate nits / % alongside current live screen brightness.
  - Onboarding sheet / step-by-step setup status (Accessibility enabled, `oplusscreenmode` reachable, Quick Settings tile tip).
  - Optional **idle delay slider / presets** and **per-app rate overrides** (e.g., force 144 Hz for one app, 165 Hz for another, exclude another).
- **Engine Enhancements to Consider Later:**
  - Detect active video playback (e.g., `AudioManager` / `MediaSession` or fullscreen landscape video) to drop to LTPO faster when watching movies/YouTube.
  - Optional continuous-drag / fling awareness so holding a finger down while slowly reading/dragging never prematurely parks before finger lift.
  - Boot-time state sync (`BootReceiver`) if ColorOS doesn't auto-rebind the AccessibilityService immediately on reboot.
