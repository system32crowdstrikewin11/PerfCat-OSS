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
  <img src="https://img.shields.io/badge/ABI-arm64--v8a-6366f1" alt="ARM64">
  <a href="https://system32crowdstrikewin11.github.io/PerfCat-releases/">
    <img src="https://img.shields.io/badge/Web%20Analyzer-CSV%20%2F%20JSON-38bdf8?logo=githubpages&logoColor=white" alt="Web CSV Analyzer">
  </a>
</p>

<img src="icon.svg" alt="PerfCat icon" width="112" align="left" hspace="16" vspace="4">

- **PerfCat** is a native Kotlin (Jetpack Compose / Miuix) performance-monitoring and hardware-tuning suite backed by a lightweight C telemetry daemon (`perfcat_native`).
- Built primarily around **Xiaomi Duchamp** (*POCO X6 Pro / Redmi K70E — MT6897 Dimensity 8300-Ultra, Mali-G615 MC6*), while supporting **other MediaTek, Qualcomm, Exynos/Xclipse, and PowerVR devices** through runtime sysfs discovery.
- Runs across **three privilege tiers** — **Basic Mode** (no Root, no Shizuku), **Shizuku Mode** (non-root ADB shell), and **Root Mode** — automatically unlocking only what your device and privileges support.

<br clear="left"/>

<p align="center">
  <a href="https://github.com/system32crowdstrikewin11/PerfCat-releases/releases"><b>Download Latest APK</b></a> ·
  <a href="https://system32crowdstrikewin11.github.io/PerfCat-releases/"><b>Web CSV Analyzer</b></a> ·
  <a href="#compatibility--privilege-matrix"><b>Compatibility Matrix</b></a> ·
  <a href="#included-features"><b>Features</b></a> ·
  <a href="#building-from-source"><b>Build Guide</b></a> ·
  <a href="#credits--attribution"><b>Credits</b></a>
</p>

---

## Compatibility & Privilege Matrix

| Capability | Basic *(no root / no Shizuku)* | Shizuku *(no root, UID 2000)* | Root — any device | Root — Duchamp |
|---|:--:|:--:|:--:|:--:|
| RAM / Swap & Battery / Voltage / Wattage | ✅ Android APIs + `/proc/meminfo` | ✅ | ✅ | ✅ |
| CPU clocks & load | ⚠️ Clocks if readable; freq-scaled load | ✅ `/proc/stat` or `cpuinfo` fallback | ✅ Exact `/proc/stat` + clocks | ✅ Exact `/proc/stat` + clocks |
| GPU clock, load & CPU/GPU/SoC temps | ⚠️ World-readable sysfs only | ⚠️ SELinux-dependent (`thermalservice` fallback) | ✅ Sysfs / devfreq | ✅ `gpufreqv2` / GED + sysfs |
| DDR & UFS live clocks | ❌ | ⚠️ Only if kernel allows UID 2000 read | ✅ Devfreq *(if exposed)* | ✅ Live DVFSRC DDR + UFS |
| Floating Overlays | ✅ 5 monitors *(RTSS, Classical, Mini, Temp, FPS Pill)* | ✅ All 7 monitors | ✅ All 7 monitors | ✅ All 7 monitors |
| FPS Meter & Session Recorder | ✅ Choreographer *(UI VSync pace)* | ✅ SurfaceFlinger + OGL/VK | ✅ SurfaceFlinger + OGL/VK | ✅ SurfaceFlinger + OGL/VK |
| Process Manager & Thread Monitor | ❌ | ✅ Search, sort & `am force-stop` | ✅ + `SIGKILL (-9)` | ✅ + `SIGKILL (-9)` |
| Global Refresh Rate & App Freezer | ❌ | ✅ `settings put` / `pm disable-user` | ✅ | ✅ |
| Drop Page Caches & Compact RAM | ❌ | ❌ | ✅ | ✅ |
| CPU/GPU governors, clocks, cpusets & hotplug | ❌ | ❌ | ✅ Generic sysfs/devfreq | ✅ + MT6897 profiles & `sconfig` unlock |
| ZRAM resize/algo, DDR/UFS DVFS, UFS scheduler | ❌ | ❌ | ✅ Generic *(if exposed)* | ✅ + MT6897 DDR reference steps |
| Bypass Charging, tmpfs spoofs, Charge Limit, FCC tiers & Guardian Daemon | ❌ | ❌ | ❌ Locked *(non-duchamp)* | ✅ Unlocked |

> **Auto-Detection:** Privilege resolution defaults to `Auto (Root → Shizuku → Basic)` and can be switched manually in **Settings & Probe**. GPU backends auto-detect **MediaTek Mali** (`gpufreqv2` / GED), **Qualcomm Adreno** (`kgsl-3d0`), **Samsung Exynos / Xclipse** (`/sys/kernel/gpu`, `sgpu`, DRM `gpu_busy_percent`), and **Imagination PowerVR** (`pvr` / `rgx` / `pvrsrvkm` / `debug/pvr/status`), falling back to `/sys/class/devfreq/*gpu*`. Duchamp features unlock only on codename/board `duchamp` or model `2311DRK48*` in Root mode.

---

## Requirements

- **Android 7.0 (API 24) through Android 16 (API 36)**, `arm64-v8a` (`minSdk 24`, `targetSdk 36`, `compileSdk 36`).
- **Basic Mode:** No root or Shizuku needed — only **Display over other apps** if you use floating overlays.
- **Shizuku Mode:** [Shizuku](https://shizuku.rikka.app/) active via Wireless Debugging or ADB.
- **Root Mode:** `su` from KernelSU / KernelSU Next / Magisk / APatch (`su -mm` required on Duchamp for tmpfs status/current spoofing).
- **UI Note:** Miuix declares `minSdk 26`; PerfCat overrides that floor for Android 7/7.1 and guards Android 12+ (`Build.SOC_MODEL`, blur/cutout/FGS) APIs at runtime. Android 8+ remains the best-tested target range.

---

## Included Features

- **Overview Dashboard** *(Basic / Shizuku / Root)* — Live RAM/Swap ring & bars (`SwapCached`, `Dirty`, Root-only cache drop), GPU clock/load/EGL renderer, top CPU processes *(Shizuku/Root)*, per-core histograms & clocks, live wattage, voltage, battery temp, uptime, and DDR/UFS clocks.
- **7 Draggable Floating Overlays** —
  - **MSI Afterburner / RTSS OSD** *(Basic / Shizuku / Root)*: Custom Canvas renderer with bundled condensed RTSS font (`rtss_afterburner.ttf`), color-coded `GPU`, `CPU`, `SOC`, `BAT`, `RAM`, `DDR`, and `OGL`/`VK` FPS rows (`OPENGLES` / `VULKAN` or render viewport), plus tap-to-cycle styles (**Opaque Dark RTSS Box** → **Dark Box + Live Frametime Graph** → **Transparent Outlined OSD**).
  - **Classical Monitor**, **Mini Monitor**, **Temperature Monitor** (`BAT/CPU/GPU/DDR/SOC`), and **FPS Recorder Pill** *(Basic / Shizuku / Root)*.
  - **Process Monitor** and **Thread Monitor** *(Shizuku / Root)*.
- **Synchronized 1 Hz FPS & Telemetry Recorder** — Runs FPS and telemetry on a synchronized **1.0 s (1 Hz)** cycle (**500 ms / 2 Hz** in Precision Mode). Shizuku/Root uses a 3-engine pipeline (`SurfaceFlinger --latency` → filtered `--timestats` → `dumpsys gfxinfo framestats`) with 3.2 s low-FPS retention (`0.4–5 FPS` without flashing `0`) and strict VSync tolerances (`≤ 61 FPS` on 60 FPS games, `≤ 121 FPS` at 120 Hz). Saves `.json` sessions with `.csv` export, notes, KPI grid, and 8 Canvas charts.
- **Companion Web CSV Analyzer** — Open [**PerfCat Web Analyzer**](https://system32crowdstrikewin11.github.io/PerfCat-releases/) to drag-and-drop PerfCat `*_detailed.csv`, `*_summary.csv`, or `.json` exports directly in your browser (100% client-side, no uploads) with synchronized 8-chart scrubbing, side-by-side session comparison, and 1080p PNG export.
- **Interactive PTY Terminal & On-Device Wireless ADB** — Isolated Termux-grade PTY shell (`libperfcat_pty.so`) with multi-tab Root/Basic/Shizuku/ADB sessions and Extra Keys bar, plus built-in Android 11+ Wireless Debugging pairing (`SPAKE2 + TLS 1.3`) that runs without Shizuku or a PC.
- **CPU & GPU Tuner** *(Root only)* — Runtime-discovered cluster frequency bounds/locks & governors, GPU frequency bounds/locks, DDR & UFS speed controllers, cpuset editor, and core hotplug. On Duchamp/MT6897, adds Xiaomi `thermal_message/sconfig=6` override & OEM reset plus 4 GPU profiles (`Stock Balanced`, `Gaming Dynamic`, `Battery Saver`, `Extreme Beast`).
- **Duchamp Bypass Charging Toolbox** *(Duchamp + Root only)* — Original PerfCat bypass engine (`constant_charge_current=0`, saved normal restore, `su -mm` tmpfs `"Not charging"` spoof, optional `current_now` cable-draw spoof with real `bms/current_now` readback, 5-sample average & peak USB draw, auto-restore on unplug, threshold automation, Background Guardian Daemon, Quick Settings Tile), plus `input_suspend` Charge Limit (`80/85/90/95%`) and `25–67W` FCC tiers.
- **Memory, Storage & System Utilities** — ZRAM resize/algorithm/`vm.swappiness`, page cache drop/compact, DDR/UFS devfreq & UFS I/O scheduler *(Root)*; Process Manager, Global Refresh Rate (`Auto / 60 / 90 / 120 Hz`), App Freezer, and Hardware/Sysfs Node Probe *(Shizuku & Root; Basic Mode probes readable nodes)*.

---

## Known Limitations

- **Non-root SELinux restrictions (Shizuku & Basic):** Many stock ROMs block UID 2000 or normal apps from reading `/sys/class/kgsl/*`, `/sys/class/devfreq/*`, or `/sys/class/thermal/thermal_zone*`. PerfCat falls back where possible (`thermalservice`, `cpuinfo`, `BatteryManager`) and shows `N/A` or `0` rather than faking values. Use **Settings & Probe → Re-run Hardware Probe** to inspect what your kernel exposes.
- **Basic Mode FPS:** Uses Android `Choreographer` (UI/display VSync pace), not SurfaceFlinger game render timestamps, and cannot detect `OGL`/`VK` or viewport resolution.
- **Refresh Rate & Devfreq writes:** Some OEMs enforce per-app refresh policies over global settings keys, and writable DDR/UFS devfreq nodes depend on kernel support.

---

## Building from Source

<details>
<summary><b>Toolchain &amp; Bytecode Spec</b></summary>

| Layer | Version |
|---|---|
| App Java/Kotlin bytecode | **Java 11** (`sourceCompatibility` / `targetCompatibility` / `jvmTarget = 11`, major version `55`) |
| Gradle Java toolchain | **JDK 11** on Linux/macOS/CI (`kotlin { jvmToolchain(11) }`); skipped on Termux/Android where Gradle's native `SystemInfo` is unavailable |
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
   *(If a stale third-party repo breaks `pkg install`, use `apt-get install -y openjdk-11`.)*
2. Clone and build (auto-detects Termux ARM64 `aapt2`, `$ANDROID_HOME`, platform API, Build Tools, and compiles `libperfcat_native.so`):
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

`.github/workflows/build-apk.yml` builds on every push to `main`, pull request, and manual dispatch:
- Compiles `libperfcat_native.so` (16 KB page aligned) with NDK 27, verifies Java 11 bytecode (major `55`), produces debug + release APKs and `SHA256SUMS.txt`, and updates the rolling `latest` pre-release from `main`.
- Pushing a `v*` tag (e.g. `git tag v6.3.3 && git push origin v6.3.3`) publishes a versioned GitHub Release.

Configure these repository secrets for signed CI release builds:

| Secret | Value |
|---|---|
| `PERFCAT_KEYSTORE_BASE64` | `base64 -w0 perfcat-release.jks` |
| `PERFCAT_KEYSTORE_PASSWORD` | keystore password |
| `PERFCAT_KEY_ALIAS` | `perfcat` |
| `PERFCAT_KEY_PASSWORD` | key password |

For local release signing, create a git-ignored `keystore.properties` in the repo root (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) and run `./gradlew assembleRelease`.

</details>

---

## Credits & Attribution

- **FPS monitoring backend** — [rdevz-ph/FPS-Meter-Android](https://github.com/rdevz-ph/FPS-Meter-Android) *(SurfaceFlinger `--latency` / `--timestats` capture, Graphics API detection, and Choreographer/thermal fallback approaches)*.
- **MediaTek / Duchamp tooling** — [Chandan977808/Duchamp-Essential](https://github.com/Chandan977808/Duchamp-Essential) *(MT6897 GPU profiles, GED/Mali power policies, thermal `sconfig` unlock, cpuset handling, and sysfs node map)*.
- **Interactive PTY terminal** — [termux/termux-app](https://github.com/termux/termux-app) *(`terminal-emulator` & `terminal-view`, Apache 2.0, relocated and isolated under `com.perfcat.term.*`)*.
- **Bypass charging** — Original work by the PerfCat authors (`BypassController`, Quick Settings tile, Guardian Daemon, tmpfs spoofing, and cable-draw accounting).

If you redistribute PerfCat or a derivative, please keep these credits and respect the upstream licenses.