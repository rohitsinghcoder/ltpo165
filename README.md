# LTPO 165

[![Build & Sign APK](https://github.com/rohitsinghcoder/ltpo165/actions/workflows/build-apk.yml/badge.svg)](https://github.com/rohitsinghcoder/ltpo165/actions/workflows/build-apk.yml)

**True 165 Hz UI fluidity + 1 Hz LTPO idle battery savings on OnePlus 15 (ColorOS 17) — no root required.**

---

![Design preview of the Dynamic refresh card in light and dark modes](docs/appearance.png)

Choose **Settings → Appearance → Dark, Light or System**. Dark is the default. System follows the phone’s theme. The artwork is static so it can stay on screen while the panel idles.

The large number shows your chosen peak rate. The line underneath shows whether the controller is boosting, idle or paused. Use **Motion test** to watch those states change as you swipe and stop. The exact panel frequency depends on ColorOS.

## Why LTPO 165 Exists

On the OnePlus 15 (BOE X3 panel), the `165 Hz` and `144 Hz` display timings run in a higher MIPI DSI clock domain (`1363.2 MHz`) that omits `1 Hz` ADFR tables in the kernel devicetree. As a result, locking 165 Hz via per-app tools (or even OnePlus's native 165 Hz whitelist) floors at **33 Hz** (ColorOS 17) or **55 Hz** (ColorOS 16) instead of **1 Hz**.

**LTPO 165** solves this rootlessly using ColorOS's `oplusscreenmode` display-wide token (`requestRefreshRateWithToken`, tx 13):
- **Touch / Scroll / App Switch** → boosts the entire display (including Home Launcher, Notification Shade, and apps) to **165 Hz** in **~22 ms**, without forcing Display Settings down to Standard 60 Hz.
- **Static / Idle** (configurable `1.0s`–`5.0s`) → cleanly releases the token back into ColorOS's native `1–120 Hz` LTPO domain, reaching **true `1 Hz` hardware refresh** in **~15–38 ms** (verified via Qualcomm SDM `oplus-adfr2minfps` & Developer Options refresh counter).
- **Safe by design** → token is linked to process death (`linkToDeath`), plus an instant Master ON/OFF switch and **Quick Settings Tile**.

> **Low-brightness OLED note:** Below ~50 nits (~45–50% on Android's logarithmic slider), stock ColorOS 17 intentionally clamps dark-gray screens to `30 Hz` / `120 Hz` (`10 Hz` on light screens ≤20 nits) to prevent OLED dark-gray flicker. Above 50 nits, both light and dark UIs drop to `1 Hz`.

## Features

- **1-tap Master Toggle & Quick Settings Tile** (`LTPO 165`)
- **System-Wide (`All Apps`)** with optional **Excluded Apps (Skip List)**, or **Selected Apps Only**
- **165 Hz / 144 Hz** peak selector + configurable idle timeout (`1.0s`–`5.0s`)
- **Never Park Games** (keeps games continuously at peak Hz) & **Skip Camera App**
- **Low-Brightness Guard** (skips 165 Hz switches when very dim)
- **Floating indicator** that updates only on state or theme changes and a built-in **Motion test**

## Build & Install

Works natively in **Termux (ARM64)** and on **Linux x86_64** with zero Gradle overhead (~3s build):

```bash
bash build.sh
adb install -r build/LTPO165-*.apk
```

Then open **LTPO 165** → enable **LTPO 165 Dynamic Engine** in Accessibility Settings.

## Documentation for Contributors & AI Agents

- [INTENT.md](INTENT.md) — User intent, kernel/hardware proof, non-negotiable invariants, and UI/UX roadmap.
- [AGENTS.md](AGENTS.md) — Complete agent runbook, architecture map, Termux/CI build setup, signing key config, and live ADB telemetry commands.
