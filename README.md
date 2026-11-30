<h1 align="center">PerfCat</h1>

<p align="center">
  <a href="https://github.com/system32crowdstrikewin11/PerfCat-releases/actions/workflows/build-apk.yml">
    <img src="https://github.com/system32crowdstrikewin11/PerfCat-releases/actions/workflows/build-apk.yml/badge.svg" alt="Build APK">
  </a>
  <a href="https://github.com/system32crowdstrikewin11/PerfCat-releases/releases/latest">
    <img src="https://img.shields.io/github/v/release/system32crowdstrikewin11/PerfCat-releases?label=release&color=0ea5e9" alt="Latest Release">
  </a>
  <a href="https://github.com/system32crowdstrikewin11/PerfCat-releases/commits/main">
    <img src="https://img.shields.io/github/commit-activity/m/system32crowdstrikewin11/PerfCat-releases?color=22c55e" alt="Commit Activity">
  </a>
  <img src="https://img.shields.io/badge/Android-7.0%20--%2016%20(API%2024--36)-3ddc84?logo=android&logoColor=white" alt="Android 7.0 - 16">
  <img src="https://img.shields.io/badge/ABI-arm64--v8a%20%7C%20armeabi--v7a%20%7C%20x86__64-6366f1" alt="ABIs: arm64-v8a, armeabi-v7a, x86_64">
  <a href="https://system32crowdstrikewin11.github.io/PerfCat-releases/">
    <img src="https://img.shields.io/badge/Web%20Analyzer-CSV%20%2F%20JSON-38bdf8?logo=githubpages&logoColor=white" alt="Web CSV Analyzer">
  </a>
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-MIT-f59e0b" alt="License: MIT">
  </a>
</p>

<img src="icon.svg" alt="PerfCat icon" width="112" align="left" hspace="16" vspace="4">

- **PerfCat** is a native Kotlin (Jetpack Compose / Miuix) Android performance monitoring, FPS & frametime analytics, interactive terminal, and hardware tuning suite backed by a lightweight native C telemetry engine (`perfcat_native`).
- Works universally across **MediaTek, Qualcomm Snapdragon, Samsung Exynos/Xclipse, Google Tensor, and PowerVR** devices via automatic runtime sysfs discovery and dynamic chip frequency scaling.
- Runs across **four privilege tiers** — **Basic Mode** (no Root / no Shizuku), **USB / Wireless ADB Mode** (built-in Android 11+ pairing, no PC or Shizuku), **Shizuku Mode**, and **Root Mode** — automatically unlocking every capability your device exposes.

<br clear="left"/>

<p align="center">
  <a href="https://github.com/system32crowdstrikewin11/PerfCat-releases/releases"><b>Download Latest APK</b></a> ·
  <a href="https://system32crowdstrikewin11.github.io/PerfCat-releases/"><b>Web CSV Analyzer</b></a> ·
  <a href="#features"><b>Features</b></a> ·
  <a href="#privilege-tiers"><b>Privilege Tiers</b></a> ·
  <a href="#building-from-source"><b>Build Guide</b></a> ·
  <a href="docs/DUCHAMP.md"><b>Duchamp Extras</b></a>
</p>

---

## Features

- **Live Hardware Dashboard** — Real-time RAM & ZRAM/Swap rings, GPU clock/load/EGL renderer, per-core CPU load histograms & frequencies, battery wattage/voltage/temperature, uptime, DDR/UFS clocks, and an opt-in offline/online SoC graphic database with custom crop & zoom.
- **8 Customizable Floating Overlays** —
  - **MSI Afterburner / RTSS OSD**: Custom Canvas renderer with bundled RTSS condensed font (`rtss_afterburner.ttf`), color-coded `GPU`, `CPU`, `SOC`, `BAT`, `RAM`, `DDR`, `FPS`, `0.1% Low`, and `OGL`/`VK` or viewport rows, plus tap-to-cycle styles (**Dark Box** → **Dark Box + Frametime Graph** → **Transparent OSD**).
  - **Classical Monitor**, **Mini Monitor**, **Temperature Monitor**, **PC HUD**, **FPS Recorder Pill**, **Process Monitor**, and **Thread Monitor**, with adjustable size, font scale, background opacity, and per-stat visibility toggles.
- **Synchronized FPS & Frametime Recorder** — Samples FPS and full system telemetry on a synchronized **1.0 s (1 Hz)** cycle (**500 ms / 2 Hz** in Precision Mode) using `SurfaceFlinger --latency` → `--timestats` → `gfxinfo` (or `Choreographer` in Basic Mode). Saves sessions with **AVG / MIN / MAX / 5% Low / 0.1% Low / Smoothness** KPIs, 8 dynamic chip-scaled charts with tappable series highlighting, 1080p PNG report export, and CSV/JSON exports.
- **Companion Web CSV Analyzer** — Drag and drop PerfCat `*_detailed.csv`, `*_summary.csv`, or `.json` files into [**PerfCat Web Analyzer**](https://system32crowdstrikewin11.github.io/PerfCat-releases/) (100% local in-browser, zero uploads) for synchronized 8-chart scrubbing, side-by-side session comparison, raw table inspection, and PNG export.
- **Isolated Interactive PTY Terminal** — Built-in Termux-grade VT100/xterm-256color emulator (`libperfcat_pty.so`, isolated under `com.perfcat.term.*` with zero interference with Termux) supporting multi-tab **Root (PTY)**, **Basic (PTY)**, **Shizuku**, and **ADB** shells, pinch-to-zoom, hardware keyboards, and a 2-row Extra Keys bar.
- **Built-In USB & On-Device Wireless ADB** — Elevate PerfCat to UID 2000 directly on-device via Android 11+ Wireless Debugging (`SPAKE2 + TLS 1.3`) without needing Shizuku or a PC, running on a dedicated loopback port range (`47891–47899`).
- **System, Memory & Kernel Tuning (Root)** — Runtime-discovered CPU cluster bounds/locks & governors, GPU frequency bounds/locks, DDR & UFS devfreq locks, ZRAM resize/algorithm/`vm.swappiness`, page cache drop/compact, `uclamp` / MGLRU / TCP congestion / I/O scheduler controls, universal charge limit, Process Manager, Global Refresh Rate (`Auto / 60 / 90 / 120 Hz`), App Freezer, and a live Hardware/Sysfs Probe.
- **Device-Specific Extensions** — Optional Xiaomi Duchamp (*POCO X6 Pro / Redmi K70E*) hardware extras are documented separately in [`docs/DUCHAMP.md`](docs/DUCHAMP.md).

---

## Privilege Tiers

| Capability | Basic *(no root / no ADB)* | USB / Wireless ADB & Shizuku *(UID 2000)* | Root *(su)* |
|---|:--:|:--:|:--:|
| RAM / Swap & Battery / Voltage / Wattage | ✅ Android APIs + `/proc/meminfo` | ✅ | ✅ |
| CPU clocks & load | ⚠️ Clocks if readable; freq-scaled load | ✅ `/proc/stat` or `cpuinfo` | ✅ Exact `/proc/stat` + clocks |
| GPU clock, load & thermal sensors | ⚠️ Readable sysfs only | ⚠️ SELinux-dependent (`thermalservice` fallback) | ✅ Full sysfs / devfreq |
| DDR & UFS live clocks | ❌ | ⚠️ Kernel-dependent | ✅ Devfreq / DVFSRC *(if exposed)* |
| Floating Overlays | ✅ 6 monitors *(RTSS, Classical, Mini, Temp, PC HUD, FPS Pill)* | ✅ All 8 monitors | ✅ All 8 monitors |
| FPS Meter, Session Recorder & Web CSV Export | ✅ Choreographer *(VSync pace)* | ✅ SurfaceFlinger + OGL/VK + Viewport | ✅ SurfaceFlinger + OGL/VK + Viewport |
| Interactive PTY Terminal | ✅ Local PTY (`sh` / `bash`) | ✅ UID 2000 shell + local PTY | ✅ Root PTY (`bash` / BusyBox `ash`) |
| Process Manager, Refresh Rate & App Freezer | ❌ | ✅ Search, sort, `am force-stop`, `settings put`, `pm disable-user` | ✅ + `SIGKILL (-9)` |
| CPU/GPU/DDR/UFS Tuning, ZRAM, Kernel Mgr & Charge Control | ❌ | ❌ | ✅ Full hardware control |

> **Auto-Detection:** Privilege resolution defaults to `Auto (Root → Shizuku → ADB → Basic)` and can be switched manually in **Settings & Probe**. GPU backends auto-detect **MediaTek Mali**, **Qualcomm Adreno (`kgsl-3d0`)**, **Samsung Exynos / Xclipse**, and **Imagination PowerVR**, falling back to `/sys/class/devfreq/*gpu*`. Chart Y-axis ceilings automatically scale to each chip's advertised maximum CPU, GPU, and DDR frequencies.

---

## Requirements

- **Android 7.0 (API 24) through Android 16 (API 36)** — separate per-ABI APKs for `arm64-v8a`, `armeabi-v7a`, and `x86_64` (`minSdk 24`, `targetSdk 36`, `compileSdk 36`).
- **Basic Mode:** Only **Display over other apps** if using floating overlays.
- **Wireless ADB / Shizuku Mode:** Android 11+ Wireless Debugging (built directly into PerfCat) or [Shizuku](https://shizuku.rikka.app/).
- **Root Mode:** `su` from KernelSU / KernelSU Next / Magisk / APatch.

---

## Known Limitations

- **Non-root SELinux restrictions (Basic / Shizuku / ADB):** Some stock ROMs restrict non-root reads to `/sys/class/kgsl/*`, `/sys/class/devfreq/*`, or `/sys/class/thermal/thermal_zone*`. PerfCat falls back where possible (`thermalservice`, `cpuinfo`, `BatteryManager`) and reports `N/A` or `0` instead of faking numbers. Use **Settings & Probe → Re-run Hardware Probe** to inspect available nodes on your kernel.
- **Basic Mode FPS:** Uses Android `Choreographer` (UI VSync pace) rather than SurfaceFlinger game render timestamps.
- **Refresh Rate & Devfreq writes:** Some OEMs enforce per-app refresh policies over global settings keys, and writable DDR/UFS devfreq nodes depend on kernel support.

---

## Building from Source

<details>
<summary><b>Toolchain &amp; Bytecode Spec</b></summary>

| Layer | Version |
|---|---|
| App Java/Kotlin bytecode | **Java 11** (`sourceCompatibility` / `targetCompatibility` / `jvmTarget = 11`, major version `55`) |
| Gradle Java toolchain | **JDK 11** on Linux/macOS/CI (`kotlin { jvmToolchain(11) }`); skipped on Termux/Android |
| Core-library desugaring | **Disabled** |
| Gradle / AGP runtime | JDK 17+ (Gradle `8.11.1`, AGP `8.7.3`, Kotlin `2.0.21`) |
| Android SDK / NDK | `compileSdk 36`, `targetSdk 36`, `minSdk 24`, NDK `27.0.12077973` |

</details>

<details>
<summary><b>Building in Termux (ARM64)</b></summary>

1. Install packages in Termux:
   ```bash
   pkg install git openjdk-17 openjdk-11 aapt2 unzip clang
   ```
2. Clone and build:
   ```bash
   git clone https://github.com/system32crowdstrikewin11/PerfCat-releases.git
   cd PerfCat-releases
   chmod +x build-termux.sh gradlew
   ./build-termux.sh assembleDebug
   ```
3. Install the APK:
   ```bash
   su -c "pm install -r app/build/outputs/apk/debug/app-debug.apk"
   ```

</details>

<details>
<summary><b>GitHub Actions CI &amp; Release Signing</b></summary>

`.github/workflows/build-apk.yml` builds on every push to `main`, pull request, tag (`v*`), and manual dispatch:
- Compiles `libperfcat_native.so`, `libperfcat_adb.so`, and `libperfcat_pty.so` (16 KB page-aligned) with NDK 27, verifies Java 11 bytecode, and publishes debug + release APKs with `SHA256SUMS.txt`.
- Configure repository secrets `PERFCAT_KEYSTORE_BASE64`, `PERFCAT_KEYSTORE_PASSWORD`, `PERFCAT_KEY_ALIAS`, and `PERFCAT_KEY_PASSWORD` for signed CI releases, or create a git-ignored `keystore.properties` locally.

</details>

---

## Credits & License

- **FPS monitoring backend** — [rdevz-ph/FPS-Meter-Android](https://github.com/rdevz-ph/FPS-Meter-Android) *(SurfaceFlinger `--latency` / `--timestats` capture, Graphics API detection, and fallback techniques)*.
- **MediaTek hardware tooling** — [Chandan977808/Duchamp-Essential](https://github.com/Chandan977808/Duchamp-Essential) *(GPU profiles, GED/Mali power policies, thermal `sconfig`, and sysfs node references)*.
- **Interactive PTY terminal** — [termux/termux-app](https://github.com/termux/termux-app) *(`terminal-emulator` & `terminal-view`, Apache 2.0, relocated and isolated under `com.perfcat.term.*`)*.
- **Bypass charging & core telemetry suite** — Original work by the PerfCat authors.

Licensed under the [**MIT License**](LICENSE) (see `LICENSE` for third-party component notices).
