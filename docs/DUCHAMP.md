# Xiaomi Duchamp Hardware Extras (`POCO X6 Pro` / `Redmi K70E`)

PerfCat works universally across Android devices, and automatically unlocks additional board-specific hardware controls when running in **Root Mode** on **Xiaomi Duchamp** (`duchamp` / model `2311DRK48*`, MediaTek Dimensity 8300-Ultra `MT6897` + Mali-G615 MC6).

All features listed below stay safely locked on non-Duchamp devices and in non-root modes (`Basic`, `ADB`, `Shizuku`).

---

## Unlocked Hardware Controls (Duchamp + Root)

### 1. Bypass Charging Engine (`BypassController`)
- **Zero-Current Charge Cut (`constant_charge_current=0`):** Cuts battery charging while keeping USB power flowing to the device so battery temperature stays flat during extended gaming or stress tests.
- **Automatic Normal-Current Restore:** Saves your device's stock `constant_charge_current` before enabling bypass and restores it cleanly when turned off or unplugged.
- **`su -mm` `tmpfs` Status & Current Spoofing:**
  - Optional `"Not charging"` mount over `/sys/class/power_supply/battery/status` so system UI and apps do not treat bypass as fast charging.
  - Optional `current_now` cable-draw spoof while preserving real battery current readback via `/sys/class/power_supply/bms/current_now`.
- **USB Cable Power Telemetry:** Tracks 5-sample smoothed USB draw (`W`) and session peak cable wattage.
- **Automation & Safety:**
  - Auto-disable bypass and clean up `tmpfs` mounts on charger unplug.
  - Configurable battery percentage threshold automation (auto-enable bypass at target `%`, auto-resume charging below `target - 2%`).
  - **Background Guardian Daemon (`PerfCatDaemonService`)** and **Quick Settings Tile (`BypassTileService`)** to guard against kernel/thermal resets.

### 2. Charge Limit & FCC Wattage Tiers
- **`input_suspend` Charge Limit:** Halts charging at `80%`, `85%`, `90%`, or `95%`.
- **Fast-Charge Current (FCC) Tiers:** Quick presets for `25W`, `33W`, `45W`, `55W`, and `67W` charging caps when bypass is off.

### 3. MT6897 GPU, Thermal & DDR Extras
- **Xiaomi Thermal `sconfig` Override:** Toggle `thermal_message/sconfig=6` with one-tap OEM reset.
- **MT6897 Mali-G615 GPU Profiles:** `Stock Balanced`, `Gaming Dynamic`, `Battery Saver`, and `Extreme Beast` profiles coordinating GED DVFS and Mali power policies.
- **MT6897 LPDDR5X DVFSRC Reference Steps:** Granular DDR speed lock support alongside live DVFSRC frequency readback.

---

## Requirements for Duchamp Extras

- Device codename/board `duchamp` or model prefix `2311DRK48`.
- **Root access (`su`)** with global mount namespace support (`su -mm`, standard on KernelSU, KernelSU Next, Magisk, and APatch) if using `tmpfs` status/current spoofing.
- Unrestricted battery optimization recommended when using the Background Guardian Daemon.
