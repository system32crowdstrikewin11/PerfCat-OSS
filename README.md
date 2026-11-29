<p align="center">
  <img src="icon.svg" alt="PerfCat icon" width="120" height="120">
</p>

# PerfCat

[![Build APK](https://github.com/system32crowdstrikewin11/PerfCat-releases/actions/workflows/build-apk.yml/badge.svg)](https://github.com/system32crowdstrikewin11/PerfCat-releases/actions/workflows/build-apk.yml)

Android performance-monitoring and hardware-tuning suite built in Kotlin (Jetpack Compose / Miuix) with a lightweight native C telemetry daemon (`perfcat_native`). Designed primarily around **Xiaomi Duchamp (POCO X6 Pro / Redmi K70E — MT6897 Dimensity 8300-Ultra, Mali-G615 MC6)**, with runtime hardware discovery and three privilege tiers so it works across other Android devices as well:

- **Basic Mode (no Root, no Shizuku)** — works out of the box using standard Android APIs (`BatteryManager`, `ActivityManager`, `Choreographer`, EGL) plus any directly readable `/proc` or `/sys` nodes on the device.
- **Shizuku Mode (no Root)** — runs the native C telemetry binary and privileged shell commands through a [Shizuku](https://shizuku.rikka.app/) `UserService` (ADB shell UID 2000) to unlock real SurfaceFlinger FPS, OGL/Vulkan detection, floating monitors, Process Manager (`am force-stop`), Refresh Rate switcher, and App Freezer.
- **Root Mode (any device / Duchamp)** — unlocks kernel-level tuning (CPU/GPU/DDR/UFS clocks, governors, cpusets, hotplug, ZRAM, I/O scheduler, cache drop). **Duchamp-only hardware features** (Bypass Charging, tmpfs status/current spoofs, Charging Limits, FCC tiers, Xiaomi thermal `sconfig` unlock, MT6897 DDR reference steps, and the Guardian Daemon) unlock **only** on `duchamp` in Root mode and remain locked everywhere else.

Prebuilt APKs are published on the [Releases](https://github.com/system32crowdstrikewin11/PerfCat-releases/releases) page.

---

## Compatibility & Privilege Matrix

| Capability | Basic (no root / no Shizuku) | Shizuku (no root, UID 2000) | Root — any device | Root — Duchamp |
|---|:--:|:--:|:--:|:--:|
| RAM / Swap & Battery / Voltage / Wattage | ✅ Android APIs + `/proc/meminfo` | ✅ | ✅ | ✅ |
| CPU clocks & load | ⚠️ Clocks if readable; freq-scaled load | ✅ `/proc/stat` or `cpuinfo` fallback | ✅ Exact `/proc/stat` + clocks | ✅ Exact `/proc/stat` + clocks |
| GPU clock, load & CPU/GPU/SoC temps | ⚠️ Only if kernel exposes world-readable sysfs | ⚠️ SELinux-dependent (`thermalservice` fallback) | ✅ Sysfs / devfreq | ✅ `gpufreqv2` / GED + sysfs |
| DDR & UFS live clocks | ❌ | ⚠️ Only if kernel allows UID 2000 read | ✅ Devfreq (if exposed) | ✅ Live DVFSRC DDR + UFS |
| Floating Overlays | ✅ 5 monitors (RTSS, Classical, Mini, Temp, FPS Pill) | ✅ All 7 monitors | ✅ All 7 monitors | ✅ All 7 monitors |
| FPS Meter & Session Recorder | ✅ Choreographer (UI VSync pace) | ✅ SurfaceFlinger + OGL/VK (`--latency` / `--timestats` / `gfxinfo`) | ✅ SurfaceFlinger + OGL/VK | ✅ SurfaceFlinger + OGL/VK |
| Process Manager & Thread Monitor | ❌ | ✅ Search, sort & `am force-stop` | ✅ + `SIGKILL (-9)` | ✅ + `SIGKILL (-9)` |
| Global Refresh Rate & App Freezer | ❌ | ✅ (`settings put` / `pm disable-user`) | ✅ | ✅ |
| Drop Page Caches & Compact RAM | ❌ | ❌ | ✅ | ✅ |
| CPU/GPU governors, clocks, cpusets & hotplug | ❌ | ❌ | ✅ Generic sysfs/devfreq | ✅ + MT6897 profiles & `sconfig` unlock |
| ZRAM resize/algo, DDR/UFS DVFS, UFS I/O scheduler | ❌ | ❌ | ✅ Generic (if exposed) | ✅ + MT6897 DDR reference steps |
| Bypass Charging, tmpfs spoofs, Charge Limit, FCC tiers & Guardian Daemon | ❌ | ❌ | ❌ Locked (`non-duchamp`) | ✅ Unlocked |

### Hardware Detection & Privilege Notes
- **Privilege resolution:** Defaults to `Auto (Root → Shizuku → Basic)`. You can switch manually between **Auto**, **Basic**, **Shizuku**, and **Root** in **Settings & Probe**; the active tier is shown as a badge (`ROOT`, `SHIZUKU`, or `BASIC`) in the top bar.
- **GPU backends:** Auto-detects MediaTek Mali (`gpufreqv2` / GED / `13000000.mali`), Qualcomm Adreno (`kgsl-3d0` + devfreq/platform fallbacks), Samsung Exynos / Xclipse (`/sys/kernel/gpu`, `sgpu`, and DRM `gpu_busy_percent` fallbacks), and Imagination PowerVR (`pvr` / `rgx` / `powervr` devfreq, `pvrsrvkm`, and `debug/pvr/status`), with a generic `/sys/class/devfreq/*gpu*` fallback.
- **Multi-SoC CPU discovery:** Detects core counts (`1–12` cores) and `/sys/devices/system/cpu/cpufreq/policy*` clusters dynamically rather than assuming a fixed `4+3+1` layout.
- **Duchamp detection:** Matches codename/board `duchamp` or model prefix `2311DRK48*` (POCO X6 Pro / Redmi K70E).

---

## Requirements
- **Android 7.0 (API 24) through Android 16 (API 36)**, `arm64-v8a` (`minSdk 24`, `targetSdk 36`, `compileSdk 36`).
- **Basic Mode:** No root or Shizuku required — only the standard **Display over other apps** permission if you want floating overlays.
- **Shizuku Mode:** [Shizuku](https://shizuku.rikka.app/) running via Wireless Debugging or ADB.
- **Root Mode:** `su` from KernelSU / KernelSU Next / Magisk / APatch. Duchamp-exclusive power features additionally require `duchamp` hardware and `su -mm` (mount-master) for tmpfs status/current spoofing.
- **UI compatibility note:** Miuix officially declares `minSdk 26`; PerfCat overrides that manifest floor for Android 7/7.1 and guards Android 12+ (`Build.SOC_MODEL`, blur/cutout/FGS) APIs at runtime. Android 8+ remains the best-tested target range.

---

## Included Features
- **Overview Dashboard** *(Basic / Shizuku / Root)*: Live RAM/Swap ring & bars (`SwapCached`, `Dirty`, plus Root-only cache drop), GPU clock/load/EGL renderer readout, top CPU processes *(Shizuku/Root)*, per-core histograms & clocks, live wattage, voltage, battery temperature, uptime, and DDR/UFS clocks.
- **7 Draggable Floating Overlays**:
  - **MSI Afterburner / RTSS OSD** *(Basic / Shizuku / Root)*: Custom Canvas renderer with a bundled squared condensed RTSS font (`rtss_afterburner.ttf`), color-coded `GPU`, `CPU`, `SOC`, `BAT`, `RAM`, `DDR`, and `OGL`/`VK` FPS rows, render viewport readout, and tap-to-cycle styles (**Opaque Dark RTSS Box** → **Dark Box + Live Frametime Graph** → **Transparent Outlined OSD**).
  - **Classical Monitor**, **Mini Monitor**, **Temperature Monitor** (`BAT/CPU/GPU/DDR/SOC`), and **FPS Recorder Pill** *(Basic / Shizuku / Root)*.
  - **Process Monitor** and **Thread Monitor** *(Shizuku / Root)*.
- **Synchronized 1 Hz FPS & Telemetry Recorder**:
  - Runs FPS and telemetry on a synchronized **1.0 s (1 Hz)** cycle (or **500 ms / 2 Hz** in **Precision Monitor** mode).
  - Uses a 3-engine FPS pipeline in Shizuku/Root (`SurfaceFlinger --latency` → filtered `--timestats` → `dumpsys gfxinfo framestats`) with 3.2 s low-FPS timestamp retention (`0.4–5 FPS` without flashing `0`) and strict VSync cap tolerances (`≤ 61 FPS` for 60 FPS games, `≤ 121 FPS` at 120 Hz). Basic Mode uses Android `Choreographer`.
  - Saves sessions as `.json` with `.csv` export, editable notes, app icons, detected Graphics API & render viewport, a 2×4 KPI grid (`MAX/MIN/AVG/VARIANCE`, `≥45FPS`, `5% Low`, `MAX Temp`, `AVG W`), and 8 Canvas charts.
- **CPU & GPU Tuner** *(Root only)*: Runtime-discovered cluster frequency bounds/locks & governors, GPU frequency bounds/locks, DDR & UFS speed controllers, cpuset editor, and core hotplug toggles. On Duchamp/MT6897, unlocks Xiaomi `thermal_message/sconfig=6` override & OEM reset plus 4 GPU profiles (`Stock Balanced`, `Gaming Dynamic`, `Battery Saver`, `Extreme Beast`).
- **Duchamp Bypass Charging Toolbox** *(Duchamp + Root only)*: Original PerfCat bypass engine (`battery/constant_charge_current=0`, saved normal restore, `su -mm` tmpfs bind-mount `"Not charging"` status spoof, optional `current_now` cable-draw spoof with real `bms/current_now` readback, 5-sample average & peak USB cable draw, auto-restore on unplug, threshold automation, Background Guardian Daemon, and Quick Settings Tile), plus `input_suspend` Charge Limit Control (`80/85/90/95%`) and `25–67W` FCC tiers.
- **Memory & Storage Control** *(Root only)*: ZRAM resize, compression algorithm, `vm.swappiness`, page cache drop/compact, DDR & UFS devfreq controls, and UFS block I/O scheduler across LUNs.
- **System Utilities** *(Shizuku & Root)*: Live Process Manager, Global Refresh Rate switcher (`Auto / 60 / 90 / 120 Hz`), User App Freezer, and live Hardware/Sysfs Node Probe (also works in Basic Mode to report directly readable nodes).

---

## Known Limitations & Honest Expectations
- **Non-root SELinux restrictions (Shizuku & Basic):** Android SELinux policies on many stock Qualcomm, Exynos, and MediaTek ROMs block UID 2000 (Shizuku) or normal apps from reading `/sys/class/kgsl/kgsl-3d0/*`, `/sys/class/devfreq/*`, or certain `/sys/class/thermal/thermal_zone*` files. When blocked by the kernel, PerfCat falls back where possible (e.g. `dumpsys thermalservice`, `dumpsys cpuinfo`, `BatteryManager`) and displays `N/A` or `0` rather than fabricating numbers. Run **Settings & Probe → Re-run Hardware Probe** to see exactly what your kernel exposes.
- **Basic Mode FPS accuracy:** Without Shizuku or Root, Android does not allow reading SurfaceFlinger frame timestamps from other apps. Basic Mode uses `Choreographer`, which reflects UI/display VSync pacing rather than true game render FPS, and cannot detect `OGL`/`VK` or render viewport resolution.
- **Refresh Rate overrides:** Writing `peak_refresh_rate` / `min_refresh_rate` / `miui_refresh_rate` works on MIUI/HyperOS and many AOSP ROMs, but some OEMs enforce per-app refresh rate policies that ignore global settings keys.
- **Devfreq & UFS clock lock support:** Availability of DDR/UFS frequency tables and writable `min_freq`/`max_freq` nodes depends on the device kernel; kernels that do not expose or permit writes to a devfreq node will skip or reject those controls safely.

---

## Toolchain
| Layer | Version |
|---|---|
| App Java/Kotlin bytecode | **Java 11** (`sourceCompatibility` / `targetCompatibility` / `jvmTarget = 11`) |
| Gradle Java toolchain | **JDK 11** on Linux/macOS/CI (`kotlin { jvmToolchain(11) }`); on Termux/Android Gradle's native toolchain service is unavailable, so the Gradle JVM compiles with `source/target 11` |
| Core-library desugaring | **disabled** — no `coreLibraryDesugaring` dependency |
| Gradle / AGP runtime | JDK 17+ (AGP 8.x requirement) |
| Gradle wrapper | 8.11.1 |
| Android Gradle Plugin | 8.7.3 |
| Kotlin | 2.0.21 |
| Android SDK | `compileSdk 36`, `targetSdk 36`, `minSdk 24` |
| NDK | 27.0.12077973 (arm64 native engine) |

PerfCat compiles the app with a **real JDK 11 toolchain** (`kotlin { jvmToolchain(11) }`): Kotlin and Java sources are compiled by JDK 11 `kotlinc`/`javac` to Java 11 bytecode (class-file major version **55**) with core-library desugaring disabled. Only the Gradle/AGP harness runs on JDK 17+. On **Termux/Android**, `jvmToolchain(11)` is skipped automatically because Gradle's native `SystemInfo` service is unavailable there, while `sourceCompatibility`/`targetCompatibility = 11` still emits Java 11 bytecode.

---

## Building in Termux (ARM64)
1. Install required packages in Termux:
   ```bash
   pkg install git openjdk-17 openjdk-11 aapt2 unzip clang
   ```
   `openjdk-17` runs the Gradle/AGP harness; `openjdk-11` provides the JDK 11 toolchain where supported. If a stale third-party repo makes `pkg install` fail, use `apt-get install -y openjdk-11`. The Gradle version is pinned by the bundled wrapper (`8.11.1`).
2. Clone the repo and build with the Termux helper (auto-detects Termux ARM64 `aapt2`, `$ANDROID_HOME`, platform API, Build Tools, and compiles `libperfcat_native.so` via `clang`):
   ```bash
   git clone https://github.com/system32crowdstrikewin11/PerfCat-releases.git
   cd PerfCat-releases
   chmod +x build-termux.sh gradlew
   ./build-termux.sh assembleDebug
   ```
3. Install the built APK (via root, ADB, or normal package installer):
   ```bash
   su -c "pm install -r app/build/outputs/apk/debug/app-debug.apk"
   ```

The launcher icon is generated from `icon.svg` (legacy PNG mipmaps plus an adaptive icon with a 66dp-safe-zone foreground).

---

## Building with GitHub Actions
`.github/workflows/build-apk.yml` builds on every push to `main`, every pull request, and manual dispatch:

- Runs Gradle/AGP on JDK 17 and compiles the app with JDK 11 (`jvmToolchain(11)`), asserting all compiled Kotlin classes are Java 11 bytecode (major version 55).
- Uses Android SDK 36, Build Tools 36.0.0, and NDK 27.
- Compiles the native C telemetry engine `app/src/main/c/perfcat_native.c` into `app/src/main/jniLibs/arm64-v8a/libperfcat_native.so` (16 KB page aligned, used by both Root and Shizuku modes).
- Produces `PerfCat-<version>-debug.apk` and a **signed** `PerfCat-<version>-release.apk` when signing secrets are configured (or `PerfCat-<version>-release-unsigned.apk` otherwise).
- Verifies the release signature with `apksigner verify --print-certs`, generates `SHA256SUMS.txt`, uploads artifacts, and updates the rolling `latest` pre-release from `main`.
- Pushing a `v*` tag (e.g. `git tag v6.3.3 && git push origin v6.3.3`) creates a versioned GitHub Release with the APKs attached.

### Release Signing
Release builds are signed using repository secrets (never committed to git):

| Secret | Value |
|---|---|
| `PERFCAT_KEYSTORE_BASE64` | `base64 -w0 perfcat-release.jks` |
| `PERFCAT_KEYSTORE_PASSWORD` | keystore password |
| `PERFCAT_KEY_ALIAS` | `perfcat` |
| `PERFCAT_KEY_PASSWORD` | key password |

To sign locally instead, create a git-ignored `keystore.properties` in the repo root:

```properties
storeFile=perfcat-release.jks
storePassword=...
keyAlias=perfcat
keyPassword=...
```

then run `./gradlew assembleRelease` and install `app/build/outputs/apk/release/app-release.apk`.

> Keep `perfcat-release.jks` and its passwords backed up — losing them prevents in-place updates over existing signed installs. Switching between debug and release builds also requires uninstalling once because the signing keys differ.

---

## Credits & Attribution
PerfCat stands on the shoulders of these projects:

- **FPS monitoring backend** — [rdevz-ph/FPS-Meter-Android](https://github.com/rdevz-ph/FPS-Meter-Android). The SurfaceFlinger `--latency` / `--timestats` capture, Graphics API detection, and Choreographer/thermal fallback approaches used by PerfCat are derived from this project. Huge thanks to its author.
- **MediaTek / Duchamp tooling** — [Chandan977808/Duchamp-Essential](https://github.com/Chandan977808/Duchamp-Essential). Most of the MT6897-specific tuning work here (GPU profiles, GED/Mali power policies, thermal `sconfig` unlock, cpuset handling, and sysfs node map) was made possible by this project. Huge thanks to its author.
- **Bypass charging** — the bypass-charging implementation (`BypassController`, Quick Settings tile, Guardian Daemon, tmpfs spoofing, and cable-draw accounting) is original work by the PerfCat authors and is **not** copied from either project above.

If you redistribute PerfCat or a derivative, please keep these credits and respect the upstream licenses.
