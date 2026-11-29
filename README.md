<div align="center">

  <h1>PerfCat</h1>

  <p>
    <a href="https://github.com/system32crowdstrikewin11/PerfCat-releases/actions/workflows/build-apk.yml">
      <img src="https://img.shields.io/github/actions/workflow/status/system32crowdstrikewin11/PerfCat-releases/build-apk.yml?label=Build%20APK&style=flat-square" alt="Build APK">
    </a>
    <img src="https://img.shields.io/badge/API-24%E2%80%9336-22c55e?style=flat-square" alt="API 24–36">
    <img src="https://img.shields.io/badge/ABI-arm64--v8a-38bdf8?style=flat-square" alt="arm64-v8a">
    <img src="https://img.shields.io/badge/version-6.3.3-f59e0b?style=flat-square" alt="Version 6.3.3">
    <a href="https://github.com/system32crowdstrikewin11/PerfCat-releases/releases">
      <img src="https://img.shields.io/badge/APK-Releases-a855f7?style=flat-square" alt="Releases">
    </a>
  </p>

  <p>
    <a href="#compatibility--modes">Modes &amp; Compatibility</a> •
    <a href="#features">Features</a> •
    <a href="#limitations">Limitations</a> •
    <a href="#building">Building</a> •
    <a href="#credits">Credits</a>
  </p>

</div>

---

<img align="left" src="icon.svg" width="96" height="96" alt="PerfCat icon" />

* **PerfCat** is an Android performance-monitoring and hardware-tuning app built in Kotlin (Compose / Miuix) with a native C telemetry binary (`perfcat_native`).
* Primary target is **Xiaomi Duchamp** (POCO X6 Pro / Redmi K70E — MT6897 Dimensity 8300-Ultra, Mali-G615 MC6), with runtime discovery and three privilege tiers so it also runs on other Android devices.
* Prebuilt APKs are posted on the [Releases](https://github.com/system32crowdstrikewin11/PerfCat-releases/releases) page.

<br clear="left" />

---

## Compatibility & Modes

| Capability | Basic (no root / Shizuku) | Shizuku (UID 2000) | Root — any device | Root — Duchamp |
|---|:--:|:--:|:--:|:--:|
| RAM / Swap & Battery (`%`, `V`, `mA`, `W`, `°C`) | ✅ | ✅ | ✅ | ✅ |
| CPU clocks & load | ⚠️ Clocks if readable | ✅ `/proc/stat` / `cpuinfo` | ✅ Exact `/proc/stat` | ✅ Exact `/proc/stat` |
| GPU clock, load & CPU/GPU/SoC temps | ⚠️ Kernel-dependent | ⚠️ SELinux-dependent | ✅ Sysfs / devfreq | ✅ `gpufreqv2` / GED + sysfs |
| DDR & UFS live clocks | ❌ | ⚠️ If readable | ✅ Devfreq (if exposed) | ✅ Live DVFSRC DDR + UFS |
| Floating Overlays | ✅ 5 monitors | ✅ All 7 monitors | ✅ All 7 monitors | ✅ All 7 monitors |
| FPS Meter & Recorder | ✅ Choreographer | ✅ SurfaceFlinger + `OGL`/`VK` | ✅ SurfaceFlinger + `OGL`/`VK` | ✅ SurfaceFlinger + `OGL`/`VK` |
| Process Mgr & Refresh / Freezer | ❌ | ✅ Force-stop, Hz & freeze | ✅ + `SIGKILL`, Hz & freeze | ✅ + `SIGKILL`, Hz & freeze |
| Cache Drop & CPU/GPU/ZRAM/UFS Tuning | ❌ | ❌ | ✅ Generic (if exposed) | ✅ + MT6897 profiles & `sconfig` |
| Bypass Charging, Spoofs, Limit, FCC & Daemon | ❌ | ❌ | ❌ Locked (`non-duchamp`) | ✅ Unlocked |

* **Privilege tiers:** Defaults to `Auto (Root → Shizuku → Basic)`, switchable in **Settings & Probe** (`ROOT`, `SHIZUKU`, or `BASIC` badge in the top bar).
* **GPU & SoC support:** MediaTek Mali (`gpufreqv2` / GED / `13000000.mali`), Qualcomm Adreno (`kgsl-3d0` + devfreq/platform fallbacks), Samsung Exynos / Xclipse (`/sys/kernel/gpu`, `sgpu`, DRM `gpu_busy_percent`), Imagination PowerVR (`pvr` / `rgx` / `powervr` devfreq, `pvrsrvkm`, `debug/pvr/status`), and generic `/sys/class/devfreq/*gpu*`. CPU core count (`1–12`) and `cpufreq/policy*` clusters are discovered dynamically; `duchamp` matches device/board `duchamp` or model `2311DRK48*`.
* **Requirements:** Android 7.0–16 (`minSdk 24`, `targetSdk 36`, `compileSdk 36`), `arm64-v8a`. Basic Mode needs only overlay permission for floating HUDs; Shizuku needs a running Shizuku service; Root needs `su` (and `su -mm` + `duchamp` for Bypass Charging spoofs). Miuix (`minSdk 26`) is overridden for Android 7/7.1 with runtime checks for newer APIs (`Build.SOC_MODEL`, blur, cutout, FGS).

---

## Features

* **Overview Dashboard:** Live RAM/Swap ring & meters (`SwapCached`, `Dirty`, plus Root-only cache drop), GPU clock/load/EGL info, top processes *(Shizuku/Root)*, per-core histograms & clocks, battery/wattage/temp/uptime, and DDR/UFS clocks.
* **Floating Overlays:** **MSI Afterburner / RTSS OSD** (bundled `rtss_afterburner.ttf` font, `GPU`/`CPU`/`SOC`/`BAT`/`RAM`/`DDR`/`OGL`/`VK` rows, viewport/API status, and tap-to-cycle Dark Box / Box + Frametime Graph / Transparent OSD), **Classical**, **Mini**, **Temperature**, **FPS Recorder Pill** *(Basic / Shizuku / Root)*, plus **Process** and **Thread** monitors *(Shizuku / Root)*.
* **Synchronized 1 Hz FPS & Telemetry Recorder:** Polls FPS and telemetry together every **1.0 s** (**500 ms** in Precision Monitor mode). Uses `SurfaceFlinger --latency` → `--timestats` → `dumpsys gfxinfo framestats` in Shizuku/Root (retaining 3.2 s of history so `0.4–5 FPS` avoids flashing `0`, with `≤ 61` / `≤ 121 FPS` VSync caps) and `Choreographer` in Basic Mode. Saves `.json` sessions with `.csv` export, notes, KPI grid, and 8 charts.
* **Hardware Tuning & Power *(Root / Duchamp)*:** Cluster/GPU/DDR/UFS clock bounds & locks, governors/Mali power policy, cpusets, core hotplug, ZRAM size/algo/swappiness, and UFS I/O scheduler. On `duchamp` + Root, unlocks Bypass Charging (`constant_charge_current=0`, `su -mm` tmpfs `"Not charging"` & optional cable-draw spoofs, unplug auto-restore, threshold automation, Guardian Daemon, and QS Tile), `input_suspend` charge limits (`80–95%`), `25–67W` FCC tiers, and thermal `sconfig=6` unlock.
* **System Utilities *(Shizuku & Root)*:** Process search/sort/kill or force-stop, global refresh rate (`Auto / 60 / 90 / 120 Hz`), user app freezer, and live hardware/sysfs probe.

---

## Limitations

* **SELinux restrictions:** Stock ROM SELinux policies frequently hide `/sys/class/kgsl`, `/sys/class/devfreq`, or thermal nodes from Shizuku or non-root apps; missing or unreadable nodes report `0` or `N/A` rather than guessed values.
* **Basic Mode FPS:** Uses `Choreographer` (UI VSync pace rather than game layer FPS) and cannot read `OGL`/`VK` or render resolution without Shizuku or Root.
* **OEM & kernel variances:** Global refresh rate keys and DDR/UFS clock controls depend on OEM/kernel support and may be ignored or read-only on some builds.

---

## Building

<details>
<summary><strong>Termux (ARM64)</strong></summary>

```bash
pkg install git openjdk-17 openjdk-11 aapt2 unzip clang
git clone https://github.com/system32crowdstrikewin11/PerfCat-releases.git
cd PerfCat-releases
chmod +x build-termux.sh gradlew
./build-termux.sh assembleDebug
su -c "pm install -r app/build/outputs/apk/debug/app-debug.apk"
```

Uses `openjdk-17` for Gradle/AGP (8.11.1 / AGP 8.7.3) and compiles Java/Kotlin to Java 11 bytecode with core-library desugaring disabled (`compileSdk 36`, `targetSdk 36`, `minSdk 24`).

</details>

<details>
<summary><strong>GitHub Actions & Release Signing</strong></summary>

`.github/workflows/build-apk.yml` builds on JDK 17 with a JDK 11 toolchain (`jvmToolchain(11)`, verified for class major version 55), compiles `app/src/main/c/perfcat_native.c` into `app/src/main/jniLibs/arm64-v8a/libperfcat_native.so` (16 KB page aligned) with NDK 27, signs release APKs when signing secrets are set, updates the rolling `latest` pre-release on `main` pushes, and publishes versioned releases on `v*` tags:

```bash
git tag v6.3.3 && git push origin v6.3.3
```

Repository signing secrets: `PERFCAT_KEYSTORE_BASE64` (`base64 -w0 perfcat-release.jks`), `PERFCAT_KEYSTORE_PASSWORD`, `PERFCAT_KEY_ALIAS`, `PERFCAT_KEY_PASSWORD` — or local `keystore.properties` (`storeFile`, `storePassword`, `keyAlias`, `keyPassword`) with `./gradlew assembleRelease`. Keep `perfcat-release.jks` backed up for in-place updates; switching between debug and release signatures requires uninstalling first.

</details>

---

## Credits

* [rdevz-ph/FPS-Meter-Android](https://github.com/rdevz-ph/FPS-Meter-Android) — SurfaceFlinger `--latency` / `--timestats` capture, graphics API detection, and fallback concepts.
* [Chandan977808/Duchamp-Essential](https://github.com/Chandan977808/Duchamp-Essential) — MT6897 / Duchamp GPU profiles, GED/Mali policies, thermal `sconfig` unlock, cpuset handling, and sysfs reference paths.
* **PerfCat authors** — original bypass-charging controller (`BypassController`), Quick Settings tile, Guardian Daemon, tmpfs spoofing, and cable-draw accounting.
