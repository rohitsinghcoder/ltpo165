# LTPO 165

[![Build & Sign APK](https://github.com/rohitsinghcoder/ltpo165/actions/workflows/build-apk.yml/badge.svg)](https://github.com/rohitsinghcoder/ltpo165/actions/workflows/build-apk.yml)
[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

LTPO 165 requests **165 Hz or 144 Hz during interaction** on the OnePlus 15 with ColorOS 17. When motion settles, it releases the request so ColorOS can choose an efficient idle rate. No root, accessibility service or overlay is required for the core controller.

[Download the latest signed APK](https://github.com/rohitsinghcoder/ltpo165/releases/latest) · [Battery monitor and study guide](docs/evaluation.md)

<p align="center">
  <img src="docs/screens/cover.webp" width="820" alt="LTPO 165 on the OnePlus 15">
</p>

On-device captures show a boost request in dark mode, a return to system refresh in light mode and the motion test. These screens show the requested state, not a measurement of panel frequency.

<details>
<summary>View 3 screenshots</summary>

<p align="center">
  <a href="docs/screens/ltpo.webp"><img src="docs/screens/ltpo.webp" width="30%" alt="165 Hz boost request"></a>
  <a href="docs/screens/ltpo-light.webp"><img src="docs/screens/ltpo-light.webp" width="30%" alt="System refresh"></a>
  <a href="docs/screens/motion.webp"><img src="docs/screens/motion.webp" width="30%" alt="Motion test scale"></a>
</p>
</details>

## Why switch modes?

OnePlus specifies an adaptive 1–120 Hz range and up to 165 Hz in gaming. The tested ColorOS build has different minimum-rate tables for the high-speed and normal modes. An idle screen may reach 1 Hz in the normal mode depending on brightness and content. Neither the displayed peak nor the floating indicator measures physical panel Hz.

The service combines Android display changes with ColorOS VRR and GPU readings. It uses a token-based vendor request with a standard-priority fallback for unsupported or refused high-priority requests. These interfaces are firmware-specific. Screen lock, Battery Saver, severe heat and the optional low-light guard suspend boosting. Landscape audio is a heuristic for video.

## Using the app

- Choose **144 Hz or 165 Hz** and an idle delay from **1 to 5 seconds**. Motion can extend the delay. Use Motion test to try it.
- Use the main switch or Quick Settings tile to return to stock control. Choose Dark, Light or System in Settings.
- If you see **Release unconfirmed**, ColorOS has not confirmed that the last display request was released. Tap the Quick Settings tile to retry without changing your master setting. The controller waits for confirmation before requesting another boost.
- **Usage access** enables app identification, exclusions, selected-only mode, game holds, camera detection and payment-app detection. If you configure explicit app restrictions and identification fails, boosts pause until the app is known.
- The floating indicator is off by default and requires both usage access and overlay permission. Keep it off if you use sensitive apps. Payment detection is best effort. Compatibility with any particular bank or UPI app cannot be guaranteed.

[Preview the controls in motion](docs/controls.gif) · Tap or drag the peak and delay controls. The highlight lifts and lands, and the large number rolls with the dial. Dragging previews the setting until you lift your finger. The controls use [Android animation](https://developer.android.com/reference/android/animation/ValueAnimator#areAnimatorsEnabled()) and respect disabled animations.

## Battery monitor · v2.5

Open **Battery monitor → Record usage** to opt in. The recorder runs inside LTPO 165 and stays available when the display controller is off. It does not change your refresh settings automatically.

1. With recording on, switch **Dynamic refresh** off for a stock baseline.
2. Repeat similar activities with **Dynamic refresh** on. Keep your chosen peak and idle delay fixed. For a longer comparison, use stock in weeks 1 and 4 and dynamic in weeks 2 and 3.
3. Compare whole-phone discharge in mAh/h over 7, 28 or 90 days. Screen-on and screen-off results are separate. The 144/165 Hz filter only selects historical data.
4. Use **Match conditions** to compare similar brightness settings, manual or auto brightness, system theme and idle delay. Historical filters leave the live controller alone.
5. Swipe the **Motion test** scale in each mode while unplugged to compare frame timing in this app on Android 12 or later. The recorder also counts boosts, false wakes and failed display requests.
6. Use **Still display test** to show either dark gray or light gray for 70 seconds. Repeat at the same fixed brightness. The two backgrounds have separate results and stay out of everyday totals. ColorOS render and mode values cannot confirm a physical 1 Hz refresh.

<img src="docs/monitor.png" width="310" alt="Battery monitor with recording off and no history yet">

Charging, unsupported counters and uncertain intervals do not contribute to the drain comparison. Opening the monitor closes the current interval. Stop recording from the monitor or its notification. Data stays in a private local database with a rolling 90-day history. CSV export uses the Android file picker. Clearing history stops recording and leaves any exports intact.

Version 2.5.1 corrects the **Dim** and **Higher** filters for existing readings as well as new ones. Recheck comparisons made with those filters in 2.5.0. A still display test reports success only after its reading has been saved.

See [measurement details and limitations](docs/evaluation.md) before interpreting a difference as battery savings.

## Build & Install

Works natively in **Termux (ARM64)** and on **Linux x86_64** with zero Gradle overhead (~3s build):

```bash
bash test.sh
bash build.sh
adb install -r build/LTPO165-*.apk
```

### Optional Precision Mode (One-Time ADB Grant)
The standard mode works without ADB. Precision mode uses a broad diagnostic permission to read system activity timing. Only grant it to a build you trust. On an authorized ADB connection, if the device permits it, run

```bash
adb shell pm grant com.ltpo165.app android.permission.DUMP
```

To remove access, replace `grant` with `revoke`. Turn debugging off when finished.

### Live Diagnostics (ADB)
```bash
adb shell dumpsys activity service com.ltpo165.app/.LtpoEngineService
```

## Documentation & License

- [INTENT.md](INTENT.md) — User intent, hardware observations, payment compatibility context, and architecture principles.
- [AGENTS.md](AGENTS.md) — Complete developer/agent runbook, architecture map, Termux/CI build setup, and ADB telemetry commands.
- [LICENSE](LICENSE) — MIT License.
