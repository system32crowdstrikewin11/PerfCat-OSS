<!--
PerfCat Release Notes
Add a new `## vX.Y.Z` section at the top before tagging a release.
GitHub Actions automatically extracts the matching tag section and prepends it
above the standard PerfCat release template (and PerfCat's in-app updater shows it first).
-->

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
