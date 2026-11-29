<p align="center">
  <img src="icon.svg" alt="PerfCat icon" width="120" height="120">
</p>

# PerfCat

[![Build APK](https://github.com/system32crowdstrikewin11/PerfCat-releases/actions/workflows/build-apk.yml/badge.svg)](https://github.com/system32crowdstrikewin11/PerfCat-releases/actions/workflows/build-apk.yml)

Native Kotlin performance-monitoring and tuning suite built primarily for **Xiaomi Duchamp (POCO X6 Pro / Redmi K70E — MT6897 Dimensity 8300-Ultra, Mali-G615 MC6)**, but **not limited to it**:

- **Works on other devices** — PerfCat detects the SoC, GPU backend, CPU clusters and sysfs layout at runtime and falls back to generic paths, so it is usable on non-Duchamp MediaTek, Qualcomm and Exynos phones. Duchamp-specific controls simply stay hidden/locked there.
- **Works without root** — **Shizuku mode** runs the FPS meter, overlays, overview telemetry, process manager, refresh-rate switcher and app freezer through the Shizuku ADB shell.
- **Duchamp-only features are locked** — bypass charging, Xiaomi thermal `sconfig` unlock, MT6897 DDR reference steps, FCC tiers and the Guardian Daemon require **Duchamp + Root**; everywhere else they are shown as `LOCKED (non-duchamp device)` or `LOCKED (needs Root mode)`.

Prebuilt APKs are published on the [Releases](https://github.com/system32crowdstrikewin11/PerfCat-releases/releases) page.

## Compatibility & Privilege Matrix

| Capability | Shizuku (no root) | Root — any device | Root — Duchamp |
|---|:--:|:--:|:--:|
| Overview telemetry (CPU / RAM / battery / thermal) | ✅ | ✅ | ✅ |
| Floating overlays (7 monitors) | ✅ | ✅ | ✅ |
| FPS meter, recorder, session charts & CSV export | ✅ | ✅ | ✅ |
| Process manager | ✅ force-stop | ✅ kill | ✅ kill |
| Refresh-rate switcher, app freezer, node probe | ✅ | ✅ | ✅ |
| CPU/GPU governor & frequency tuning | ❌ | ✅ generic | ✅ + MT6897 profiles |
| ZRAM, DDR/UFS DVFS, I/O scheduler | ❌ | ✅ generic | ✅ + reference steps |
| Bypass charging, status spoof, FCC tiers | ❌ | ❌ | ✅ |
| Xiaomi thermal `sconfig` unlock, Guardian Daemon | ❌ | ❌ | ✅ |

- **GPU backends**: MediaTek Mali (`gpufreqv2` / `mtk-dvfsrc`), Qualcomm Adreno (`kgsl-3d0`) and Samsung Exynos (`sgpu` / Xclipse) are auto-detected; anything else falls back to scanning `/sys/class/devfreq/*gpu*`.
- **Other SoCs**: CPU clusters, cpusets, governors, ZRAM and UFS paths are discovered at runtime, so generic root tuning works outside MediaTek too. Missing device-specific nodes are skipped instead of failing.
- **Duchamp detection**: codename/board `duchamp` or model `2311DRK48*` (POCO X6 Pro / Redmi K70E).
- **Privilege resolution**: `Auto (Root → Shizuku fallback)` by default; the active mode is shown in the UI and in the hardware probe.

## Requirements
- **Android 7.0 (API 24) up to Android 16 (API 36)**, `arm64-v8a`. `minSdk 24`, `targetSdk 36`, `compileSdk 36`.
- **Either** root (`su` from KernelSU Next / Magisk) **or** [Shizuku](https://shizuku.rikka.app/) for non-root operation. Most telemetry and tools need one of the two; without either the app installs and opens but hardware data stays unavailable.
- Duchamp-only features additionally need the device to actually be a Duchamp **and** Root mode.
- The UI uses the Miuix library, which officially declares `minSdk 26`; PerfCat overrides that so Android 7/7.1 works, and only touches its API 31+ blur code on newer releases. Android 8+ remains the best-tested range.

## Included Features
- **Overview Dashboard** *(Root & Shizuku, any device)*: Live RAM/Swap ring & bars (`SwapCached`, `Dirty`, drop caches), GPU clock/load/driver readback, top CPU processes, per-core histograms & clocks, live wattage, voltage, battery temp, uptime, DDR & UFS clocks. Mali-G615 MC6 values are the Duchamp reference; other GPUs are read through their own backends.
- **7 Draggable Floating Overlays** *(Root & Shizuku)*: Classical Monitor (3 rings + monospace cluster readout), Mini Monitor bar, Temperature Monitor (`BAT/CPU/GPU/DDR/SOC`), FPS Recorder pill (tap to start/stop recording), Process Monitor, Thread Monitor, and the RTSS-style Afterburner overlay.
- **FPS & Full Telemetry Recorder** *(Root & Shizuku)*: SurfaceFlinger `--latency` frame timestamp capture, JSONL session storage, CSV export, editable notes, 2x4 KPI grid (`MAX/MIN/AVG/VARIANCE`, `≥45FPS`, `5% Low`, `MAX Temp`, `AVG W`), and 8 custom Canvas charts (FPS+Temp, Frame Time spikes, CPU Usage/Freq per cluster, GPU Freq/Usage, DDR MHz, Power/Capacity, CPU Temp).
- **CPU & GPU Tuner** *(Root only)*: `cpuset` editor, cluster frequency & governor pickers, and `CPU0`–`CPUn` online toggles discovered at runtime. On Duchamp/MT6897 this adds the Xiaomi `thermal_message/sconfig=6` unlock & OEM reset, 4 Duchamp Essential GPU profiles (`Stock Balanced`, `Gaming Dynamic`, `Battery Saver`, `Extreme Beast`), and GED & Mali power policy controls. On other devices only the generic controls are exposed.
- **Duchamp Bypass Charging Toolbox** *(Duchamp + Root only — locked elsewhere)*: Original PerfCat bypass-charging engine (`battery/constant_charge_current=0`, saved normal restore, `su -mm` tmpfs bind-mount status spoof `"Not charging"`, optional `current_now` cable-draw spoof with `bms/current_now` real fallback, live 5-sample average & peak USB cable draw, auto-restore on unplug, threshold automation, and Quick Settings Tile), plus `input_suspend` Charge Limit Control (80/85/90/95%) and 25–67W FCC tiers.
- **Memory & Storage Control** *(Root only)*: ZRAM resize/algorithm/swappiness, LPDDR5X DVFS (`mtk-dvfsrc-devfreq` on MTK, generic devfreq elsewhere), UFS DVFS (`112b0000.ufshci` on Duchamp), and UFS block I/O scheduler across all LUNs.
- **System Utilities** *(Root & Shizuku)*: Live Process Manager with kill, Global Refresh Rate switcher (OEM Auto / 60 / 90 / 120 Hz), App Freezer, and Live Node Probe.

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

PerfCat compiles the app with a **real JDK 11 toolchain** (`kotlin { jvmToolchain(11) }`):
Kotlin and Java sources are compiled by the JDK 11 `kotlinc`/`javac` to Java 11
bytecode, and core-library desugaring is disabled, so there is **no desugaring
step**. Gradle finds the toolchain through `org.gradle.java.installations.paths`
(set from `JDK11` in CI) or its normal auto-detection. Only the Gradle/AGP
harness itself runs on JDK 17+, because AGP 8.x refuses to start on JDK 11. CI
asserts the produced class files are major version **55** (Java 11).

On **Termux/Android** Gradle's native `SystemInfo` service is not available, so
`jvmToolchain(11)` is skipped and the Gradle JVM compiles with
`sourceCompatibility`/`targetCompatibility = 11`. The output is still Java 11
bytecode with desugaring disabled — only the *compiler JVM* differs.

## Building in Termux (ARM64)
1. Ensure packages are installed in Termux:
   ```bash
   pkg install git openjdk-17 openjdk-11 aapt2 unzip clang
   ```
   `openjdk-17` runs the Gradle/AGP harness; `openjdk-11` is the compile
   toolchain where Gradle supports it. If a stale third-party repo makes
   `pkg install` fail, use `apt-get install -y openjdk-11` instead.
   The Gradle version is pinned by the bundled wrapper (`gradle/wrapper`, Gradle 8.11.1) so the incompatible Gradle 9.x package is not needed.
2. Clone the repo and run the automated Termux builder (auto-detects the Termux ARM64 `aapt2`, `$ANDROID_HOME` platform API, and Build Tools):
   ```bash
   git clone https://github.com/system32crowdstrikewin11/PerfCat-releases.git
   cd PerfCat-releases
   chmod +x build-termux.sh gradlew
   ./build-termux.sh assembleDebug
   ```
3. Install the built APK with root:
   ```bash
   su -c "pm install -r app/build/outputs/apk/debug/app-debug.apk"
   ```

The launcher icon is generated from `icon.svg` (legacy PNG mipmaps plus an adaptive icon with a 66dp-safe-zone foreground).

## Building with GitHub Actions
`.github/workflows/build-apk.yml` builds the APK on every push to `main`, every pull request, and on manual dispatch:

- Gradle/AGP run on JDK 17, and the app is compiled by a **real JDK 11 toolchain** (`jvmToolchain(11)`, located through the `JDK11` env var) with core-library desugaring disabled. The workflow verifies the output is Java 11 bytecode (class-file major version 55).
- Android SDK 36, Build Tools 36.0.0, NDK 27.
- Compiles the native C root engine `app/src/main/c/perfcat_native.c` into `app/src/main/jniLibs/arm64-v8a/libperfcat_native.so` (16 KB page aligned).
- Produces `PerfCat-<version>-debug.apk` and a **signed** `PerfCat-<version>-release.apk` when the signing secrets are configured (otherwise it falls back to `PerfCat-<version>-release-unsigned.apk`).
- Verifies the release APK with `apksigner verify --print-certs`, writes `SHA256SUMS.txt`, uploads everything as workflow artifacts, and refreshes the rolling `latest` pre-release from `main`.
- Pushing a `v*` tag (e.g. `git tag v6.2.2 && git push origin v6.2.2`) creates a versioned GitHub Release with the APKs attached.

### Release signing
Release builds are signed with the project release key, stored **only** in repository secrets (never in git):

| Secret | Value |
|---|---|
| `PERFCAT_KEYSTORE_BASE64` | `base64 -w0 perfcat-release.jks` |
| `PERFCAT_KEYSTORE_PASSWORD` | keystore password |
| `PERFCAT_KEY_ALIAS` | `perfcat` |
| `PERFCAT_KEY_PASSWORD` | key password |

The signing certificate (SHA-256) is printed by the workflow log and the release notes. To sign locally instead, create a git-ignored `keystore.properties` in the repo root:

```properties
storeFile=perfcat-release.jks
storePassword=...
keyAlias=perfcat
keyPassword=...
```

then run `./gradlew assembleRelease` and install `app/build/outputs/apk/release/app-release.apk`.

> Keep `perfcat-release.jks` and its passwords backed up — losing them means future builds can no longer update existing installs in place. Switching from a debug build to the release build also requires one uninstall, because the signing keys differ.

## Credits & Attribution
PerfCat stands on the shoulders of these projects:

- **FPS monitoring backend** — [rdevz-ph/FPS-Meter-Android](https://github.com/rdevz-ph/FPS-Meter-Android). The SurfaceFlinger `--latency` frame-timestamp capture and FPS/frame-time accounting approach used by the recorder and overlays is derived from this project. Huge thanks to its author.
- **MediaTek / Duchamp tooling** — [Chandan977808/Duchamp-Essential](https://github.com/Chandan977808/Duchamp-Essential). Most of the MT6897-specific work here (GPU profiles, GED/Mali power policies, thermal `sconfig` unlock, cpuset handling and the sysfs node map) was made possible by this project. Huge thanks to its author.
- **Bypass charging** — the bypass-charging implementation (`BypassController`, Quick Settings tile, status spoofing and cable-draw accounting) is original work by the PerfCat authors and is **not** copied from either project above.

If you redistribute PerfCat or a derivative, please keep these credits and respect the upstream licenses.

