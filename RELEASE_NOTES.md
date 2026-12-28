<!--
PerfCat Release Notes
Add a new `## vX.Y.Z` section at the top before tagging a release.
GitHub Actions automatically extracts the matching tag section and prepends it
above the standard PerfCat release template (and PerfCat's in-app updater shows it first).
-->

## v7.5.21

### What's New
- **Responsive Multi-Resolution & Landscape UI:** PerfCat's header, Overview dashboard, Menu tiles, bottom navigation bar, and shared controls now adapt dynamically across narrow phones (`320–360 dp`), large system font scales, wide tablets, and landscape screens.
- **Full-Width SoC Chip Banner:** Redesigned the Overview CPU card with a dedicated full-width chipset header showing the complete marketing name (e.g., `Dimensity 6080` / `6020`), SoC topology/process node, live CPU temp, and total load without truncation.
- **Expanded Legacy GPU Temperature Discovery:** Added automatic fallback discovery for older Mali, MediaTek, Exynos, Google Tensor, Kirin, and Rockchip/Amlogic GPU thermal sensors across `/sys/devices/virtual/thermal/thermal_zone*`, `/sys/class/hwmon/hwmon*/temp*_input`, `/sys/devices/platform/*.tmu/*temp*`, and `/proc/mtktz/mtktsgpu`.

### What's Fixed
- **Top Header `R/O/O/T` Vertical Wrap:** Fixed the privilege badge (`ROOT` / `SHIZUKU` / `ADB` / `BASIC`) wrapping letter-by-letter vertically on narrower resolutions and larger font scales; compact screens now cleanly stack the badge under `PerfCat` with tighter action chips.
- **Fixed-Height Card Clipping:** Replaced hardcoded `.height(104.dp)` (Overview bottom stats row) and `.height(82.dp)` (Menu tiles) with `IntrinsicSize.Min` equal-height rows so text never clips at high DPI or large font scales.
- **Missing GPU Temps on Older Mali Devices:** Thermal zone discovery now validates readable positive temperatures (skipping unreadable or `-127000` sentinel zones), matches all `gpu`, `gpu1`/`gpu2`/`gpu-*`, `mtktsgpu`, `g3d` (Exynos/Tensor), `gpu-thermal`/`gpu_thermal`, `mali`, and `mfg` zones, and parses labeled/multi-token thermal files cleanly.

## v7.5.20

### What's New
- **Smart MediaTek Rebrand Chipset Detection:** Disambiguates shared-silicon MediaTek rebrands using exact `ro.soc.model` suffixes, advertised CPU/GPU max clocks, and launch API level (`ro.product.first_api_level`) — fixing **Dimensity 6080** showing as Dimensity 700 and properly distinguishing **Dimensity 6020 / 6080 / 6100+ / 6300 / 6400 / 7020 / 7025 / 7030 / 7050 / 7400 / 8000 / 8020 / 8050 / 8450 / 9000+–9400+** and **Helio G70 / G80 / G85 / G88 / G81 / G90T / G95 / G99 / G100 / G200**.
- **Legacy Mali `gpuinfo` Detection:** Reads `/sys/class/misc/mali0/device/gpuinfo` in the native engine, Hardware Probe, and Basic Mode as a GPU model fallback.

### What's Fixed
- **Older Mali GPU Clock & Load Discovery (Root / ADB / Shizuku / Basic):** Added full probing for `/sys/class/misc/mali0/device/devfreq/*/cur_freq`, `/sys/class/misc/mali0/device/cur_freq`, `/sys/devices/platform/*.mali/{clock,cur_freq,utilization}`, `/sys/class/devfreq/*.mali` & `*.gpu`, `/proc/gpufreq/gpufreq_opp_freq` (read fallback), and `/proc/mali/utilization`.
- **Multi-Token & Unit-Suffixed GPU Clock Parsing:** Fixed `0 MHz` readings when `/sys/kernel/ged/hal/current_freqency` outputs space-separated numbers (e.g., `850000 0`) or `/sys/class/misc/mali0/device/clock` includes units/labels (e.g., `450Mhz`).
- **Stub `0` / `-1` Node Fallback:** Native C engine now keeps a secondary GPU clock fallback (`g_gpu_cur_alt`) and skips dead `0` devfreq stubs or `-1` `gpu_loading` stubs instead of locking onto them.

## v7.5.19

### What's New
- **Per-Release Changelog Notes:** Tagged GitHub releases (and PerfCat's in-app Update Checker) now show **What's New** and **What's Fixed** at the top above the standard PerfCat download template, powered by `RELEASE_NOTES.md`.
- **Non-Root Mali CSF Notes:** Added clear notes in **Settings → Hardware & Sysfs Node Probe** and `README.md` explaining `/dev/mali0` cycle-counter GPU clock estimation vs. Root sysfs reads.

### What's Fixed
- **Mali CSF Non-Root Clock Probe (Final Refinement):** Upgraded `/dev/mali0` clock sampling to back-to-back contiguous `250 µs` pairs (`a → b → c`) that reject power-gated partial slices and use the median of verified continuous readings instead of single-window spikes.
- **TimeStats FPS Under-Reporting Jitter:** Smoothed 2-tick asynchronous `SurfaceFlinger --timestats` flush batching swings (such as dipping to `35 FPS` on steady `41–45 FPS` Vulkan titles when Force TimeStats is enabled) while preserving instant response to real FPS drops.

## v7.5.18

### What's New
- **Unprivileged Mali CSF GPU Telemetry (v7.5.16–v7.5.18):** Added clean-room `/dev/mali0` CSF GPU load (%) and live/max clock (MHz) fallback across Basic, ADB, and Shizuku modes.

### What's Fixed
- Tightened Mali CSF clock probes to jitter-filtered windows with steady-state early-exit and a 1-tick hold cap.
