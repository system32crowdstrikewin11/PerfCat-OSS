# PerfCat

[![Build APK](https://github.com/system32crowdstrikewin11/PerfCat-releases/actions/workflows/build-apk.yml/badge.svg)](https://github.com/system32crowdstrikewin11/PerfCat-releases/actions/workflows/build-apk.yml)

Native Kotlin root telemetry, hardware tuner, FPS recorder, and custom bypass-charging suite tailored for **Xiaomi Duchamp (POCO X6 Pro / MT6897 Dimensity 8300-Ultra, Mali-G615 MC6)** — engineered to compile cleanly on-device in **Termux + Gradle**.

Prebuilt APKs are published on the [Releases](https://github.com/system32crowdstrikewin11/PerfCat-releases/releases) page.

## Included Features
- **Overview Dashboard**: Live RAM/Swap ring & bars (`SwapCached`, `Dirty`, drop caches), Mali-G615 MC6 GPU clock/load/driver readback, top CPU processes, 8-core (`4+3+1`) per-core histograms & clocks, live wattage, voltage, battery temp, uptime, DDR & UFS clocks.
- **6 Draggable Floating Overlays**: Classical Monitor (3 rings + monospace cluster readout), Mini Monitor bar, Temperature Monitor (`BAT/CPU/GPU/DDR/SOC`), FPS Recorder pill (tap to start/stop recording), Process Monitor, and Thread Monitor.
- **FPS & Full Telemetry Recorder**: SurfaceFlinger `--latency` frame timestamp capture, JSONL session storage, CSV export, editable notes, 2x4 KPI grid (`MAX/MIN/AVG/VARIANCE`, `≥45FPS`, `5% Low`, `MAX Temp`, `AVG W`), and 8 custom Canvas charts (FPS+Temp, Frame Time spikes, CPU Usage/Freq per cluster, GPU Freq/Usage, DDR MHz, Power/Capacity, CPU Temp).
- **MT6897 CPU & GPU Tuner**: `cpuset` editor, Cluster 0/1/2 frequency & governor pickers with Xiaomi `thermal_message/sconfig=6` unlock & OEM reset, 4 Duchamp Essential GPU profiles (`Stock Balanced`, `Gaming Dynamic`, `Battery Saver`, `Extreme Beast`), GED & Mali power policy controls, and `CPU0`–`CPU7` online toggles.
- **Custom Duchamp Bypass Charging Toolbox**: Original PerfCat bypass-charging engine (`battery/constant_charge_current=0`, saved normal restore, `su -mm` tmpfs bind-mount status spoof `"Not charging"`, optional `current_now` cable-draw spoof with `bms/current_now` real fallback, live 5-sample average & peak USB cable draw, auto-restore on unplug, threshold automation, and Quick Settings Tile), plus `input_suspend` Charge Limit Control (80/85/90/95%) and 25–67W FCC tiers.
- **Memory & Storage Control**: ZRAM resize/algorithm/swappiness, LPDDR5X DVFS (`mtk-dvfsrc-devfreq`), UFS 4.0 DVFS (`112b0000.ufshci`), and UFS block I/O scheduler across all LUNs.
- **System Utilities**: Live Process Manager with kill, Global Refresh Rate switcher (OEM Auto / 60 / 90 / 120 Hz), App Freezer, and Live Node Probe.

## Building in Termux (ARM64)
1. Ensure packages are installed in Termux:
   ```bash
   pkg install git openjdk-17 aapt2 unzip clang
   ```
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

- JDK 17 + Android SDK 35 + Build Tools 35.0.0 + NDK 27.
- Compiles the native C root engine `app/src/main/c/perfcat_native.c` into `app/src/main/jniLibs/arm64-v8a/libperfcat_native.so` (16 KB page aligned).
- Produces `PerfCat-<version>-debug.apk` (installable as-is) and `PerfCat-<version>-release-unsigned.apk`.
- Uploads both as workflow artifacts, and refreshes the rolling `latest` pre-release from `main`.
- Pushing a `v*` tag (e.g. `git tag v6.2.0 && git push origin v6.2.0`) creates a versioned GitHub Release with the APKs attached.

## Credits & Attribution
PerfCat stands on the shoulders of these projects:

- **FPS monitoring backend** — [rdevz-ph/FPS-Meter-Android](https://github.com/rdevz-ph/FPS-Meter-Android). The SurfaceFlinger `--latency` frame-timestamp capture and FPS/frame-time accounting approach used by the recorder and overlays is derived from this project. Huge thanks to its author.
- **MediaTek / Duchamp tooling** — [Chandan977808/Duchamp-Essential](https://github.com/Chandan977808/Duchamp-Essential). Most of the MT6897-specific work here (GPU profiles, GED/Mali power policies, thermal `sconfig` unlock, cpuset handling and the sysfs node map) was made possible by this project. Huge thanks to its author.
- **Bypass charging** — the bypass-charging implementation (`BypassController`, Quick Settings tile, status spoofing and cable-draw accounting) is original work by the PerfCat authors and is **not** copied from either project above.

If you redistribute PerfCat or a derivative, please keep these credits and respect the upstream licenses.

