package com.perfcat.app.root

data class ThermalConfigEntry(
    val path: String,
    val name: String,
    val sizeBytes: Long,
    val hasBackup: Boolean = false,
    val hasLiveBindMount: Boolean = false,
    val hasModuleOverride: Boolean = false
)

data class ThermalTripPoint(
    val zoneName: String,
    val zoneType: String,
    val tripIndex: Int,
    val tempPath: String,
    val typePath: String,
    val tempC: Float,
    val tripType: String,
    val writable: Boolean
)

data class LoadedThermalConfig(
    val entry: ThermalConfigEntry,
    val decodedText: String = "",
    val isEncrypted: Boolean = false,
    val unsupportedReason: String? = null
) {
    val isSupported: Boolean get() = unsupportedReason == null
}

/**
 * MI Thermal Editor Backend (Xiaomi / Redmi / POCO Exclusive):
 * - Auto-discovers Xiaomi/HyperOS/MIUI thermal configs across `/odm/etc`, `/vendor/etc`, `/system/etc`, `/product/etc`.
 * - Reads raw bytes via root `base64` and decrypts AES-128-CBC (PKCS#7, key & IV = `thermalopenssl.h`) via `ThermalCrypto`.
 * - Refuses to overwrite unsupported/incompatible encrypted blobs (like `chg-only`).
 * - Validates `SS-*` parallel `trig`/`clr`/`target` arrays before saving.
 * - Re-encrypts modified text back to ciphertext bytes before `chcon` + `mount --bind` (`su -mm`) or Magisk/KSU module export.
 */
object ThermalEditorController {
    private const val BACKUP_DIR = "/data/local/tmp/perfcat_thermal_backups"
    private const val OVERRIDE_DIR = "/data/local/tmp/perfcat_thermal_overrides"
    private const val MODULE_DIR = "/data/adb/modules/perfcat_mi_thermal"
    private const val SCONFIG_NODE = "/sys/class/thermal/thermal_message/sconfig"

    private fun safeName(path: String): String =
        path.trimStart('/').replace('/', '_')

    fun discoverThermalConfigs(): List<ThermalConfigEntry> {
        if (!DeviceCaps.canUseMiThermal()) return emptyList()
        val cmd = """
            MNT_INFO=$(cat /proc/1/mountinfo 2>/dev/null)
            for D in /odm/etc /vendor/etc /system/etc /product/etc /system_ext/etc; do
              [ -d "${'$'}D" ] || continue
              for F in "${'$'}D"/thermal*.conf "${'$'}D"/*thermal*.conf "${'$'}D"/*thermal*.json "${'$'}D"/*thermal*.xml "${'$'}D"/*thermal*.map "${'$'}D"/mi_thermal*; do
                [ -f "${'$'}F" ] || continue
                SZ=$(wc -c < "${'$'}F" 2>/dev/null || echo 0)
                case "${'$'}F" in
                  *.so|*.bin|*.img|*.apk) continue ;;
                esac
                SAFE=$(printf '%s' "${'$'}F" | sed 's|^/||; s|/|_|g')
                BAK=0; [ -f "$BACKUP_DIR/${'$'}SAFE.bak" ] && BAK=1
                MNT=0; printf '%s\n' "${'$'}MNT_INFO" | grep -q " ${'$'}F " && MNT=1
                MODP="$MODULE_DIR/system/${'$'}{F#/}"
                case "${'$'}F" in
                  /system/*) MODP="$MODULE_DIR/${'$'}{F#/}" ;;
                esac
                MOD=0; [ -f "${'$'}MODP" ] && MOD=1
                printf '%s|%s|%s|%s|%s\n' "${'$'}F" "${'$'}SZ" "${'$'}BAK" "${'$'}MNT" "${'$'}MOD"
              done
            done | sort -u | head -n 90
        """.trimIndent()
        val raw = RootShell.exec(cmd)
        return raw.lines().mapNotNull { line ->
            val parts = line.trim().split('|')
            if (parts.size < 5) return@mapNotNull null
            val path = parts[0].trim()
            if (!path.startsWith("/")) return@mapNotNull null
            val sz = parts[1].trim().toLongOrNull() ?: 0L
            ThermalConfigEntry(
                path = path,
                name = path.substringAfterLast('/'),
                sizeBytes = sz,
                hasBackup = parts[2].trim() == "1",
                hasLiveBindMount = parts[3].trim() == "1",
                hasModuleOverride = parts[4].trim() == "1"
            )
        }.sortedBy { it.name.lowercase() }
    }

    /** Reads raw bytes cleanly via root base64 (up to 256 KB) and decodes plain text or AES-128-CBC ciphertext. */
    fun readConfigDecoded(entry: ThermalConfigEntry): LoadedThermalConfig {
        if (!DeviceCaps.canUseMiThermal() || entry.path.isBlank()) {
            return LoadedThermalConfig(entry, unsupportedReason = "Xiaomi device + Root required")
        }
        val esc = entry.path.replace("'", "'\\''")
        val b64 = RootShell.exec("head -c 262144 '$esc' 2>/dev/null | base64 2>/dev/null | tr -d '\\n\\r '").trim()
        if (b64.isEmpty()) {
            return LoadedThermalConfig(entry, unsupportedReason = "File is empty or unreadable")
        }
        val rawBytes = try {
            android.util.Base64.decode(b64, android.util.Base64.DEFAULT)
        } catch (e: Throwable) {
            return LoadedThermalConfig(entry, unsupportedReason = "Failed reading raw bytes (${e.message})")
        }
        return when (val dec = ThermalCrypto.decodeConfigBytes(rawBytes)) {
            is ThermalDecodeResult.PlainText -> LoadedThermalConfig(entry, decodedText = dec.text, isEncrypted = false)
            is ThermalDecodeResult.Decrypted -> LoadedThermalConfig(entry, decodedText = dec.text, isEncrypted = true)
            is ThermalDecodeResult.Unsupported -> LoadedThermalConfig(entry, unsupportedReason = dec.reason)
        }
    }

    private fun writeBytesToRootFile(destPath: String, data: ByteArray): Boolean {
        val b64 = android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP)
        val escDest = destPath.replace("'", "'\\''")
        val parent = destPath.substringBeforeLast('/', "/data/local/tmp").replace("'", "'\\''")
        val (rc, _) = RootShell.execWithExitCode(
            "mkdir -p '$parent' && printf '%s' '$b64' | base64 -d > '$escDest' && chmod 0644 '$escDest'"
        )
        return rc == 0
    }

    fun ensureBackup(origPath: String) {
        val escOrig = origPath.replace("'", "'\\''")
        val bakPath = "$BACKUP_DIR/${safeName(origPath)}.bak".replace("'", "'\\''")
        RootShell.exec(
            "mkdir -p '$BACKUP_DIR'; [ -f '$bakPath' ] || cp -f '$escOrig' '$bakPath' 2>/dev/null"
        )
    }

    private fun encodePayloadOrError(newText: String, wasEncrypted: Boolean): Pair<ByteArray?, String?> {
        val valErr = ThermalCrypto.validateConfig(newText)
        if (valErr != null) return null to "Validation error: $valErr"
        return try {
            val bytes = if (wasEncrypted) ThermalCrypto.encrypt(newText) else newText.toByteArray(Charsets.UTF_8)
            bytes to null
        } catch (e: Throwable) {
            null to "AES encryption failed: ${e.message}"
        }
    }

    fun applyLiveBindMount(origPath: String, newContent: String, wasEncrypted: Boolean): Pair<Boolean, String> {
        if (!DeviceCaps.canUseMiThermal()) return false to "Xiaomi device + Root required"
        val (payload, err) = encodePayloadOrError(newContent, wasEncrypted)
        if (payload == null) return false to (err ?: "Invalid config")

        ensureBackup(origPath)
        val ovPath = "$OVERRIDE_DIR/${safeName(origPath)}"
        if (!writeBytesToRootFile(ovPath, payload)) {
            return false to "Failed writing override file"
        }
        val escOrig = origPath.replace("'", "'\\''")
        val escOv = ovPath.replace("'", "'\\''")
        val script = """
            chcon --reference='$escOrig' '$escOv' 2>/dev/null || chcon u:object_r:vendor_configs_file:s0 '$escOv' 2>/dev/null
            umount '$escOrig' 2>/dev/null
            mount --bind '$escOv' '$escOrig' && echo MOUNT_OK || echo MOUNT_FAIL
        """.trimIndent()
        val (rc, out) = RootShell.execMasterMount(script)
        return if (rc == 0 && out.contains("MOUNT_OK")) {
            val encTag = if (wasEncrypted) " (AES re-encrypted)" else ""
            true to "Live bind-mount applied$encTag! Tap 'Restart' to reload mi_thermald."
        } else {
            false to "Bind-mount failed — use 'Magisk/KSU Mod' for persistent edit."
        }
    }

    fun exportToRootModule(origPath: String, newContent: String, wasEncrypted: Boolean): Pair<Boolean, String> {
        if (!DeviceCaps.canUseMiThermal()) return false to "Xiaomi device + Root required"
        val (payload, err) = encodePayloadOrError(newContent, wasEncrypted)
        if (payload == null) return false to (err ?: "Invalid config")

        ensureBackup(origPath)
        val relSub = if (origPath.startsWith("/system/")) origPath.removePrefix("/") else "system/${origPath.trimStart('/')}"
        val modFile = "$MODULE_DIR/$relSub"
        val propText = """
            id=perfcat_mi_thermal
            name=PerfCat MI Thermal Overrides
            version=v1.0
            versionCode=1
            author=PerfCat
            description=Systemless Xiaomi MI Thermal config edits exported by PerfCat.
        """.trimIndent() + "\n"

        if (!writeBytesToRootFile("$MODULE_DIR/module.prop", propText.toByteArray(Charsets.UTF_8))) {
            return false to "Could not create $MODULE_DIR (is Magisk/KernelSU installed?)"
        }
        if (!writeBytesToRootFile(modFile, payload)) {
            return false to "Failed writing module file $modFile"
        }
        val encTag = if (wasEncrypted) " (AES re-encrypted)" else ""
        return true to "Exported to Magisk/KernelSU module$encTag. Reboot to persist!"
    }

    fun restoreBackup(origPath: String): Pair<Boolean, String> {
        if (!DeviceCaps.canUseMiThermal()) return false to "Xiaomi device + Root required"
        val escOrig = origPath.replace("'", "'\\''")
        val relSub = if (origPath.startsWith("/system/")) origPath.removePrefix("/") else "system/${origPath.trimStart('/')}"
        val escMod = "$MODULE_DIR/$relSub".replace("'", "'\\''")
        val escOv = "$OVERRIDE_DIR/${safeName(origPath)}".replace("'", "'\\''")
        RootShell.execMasterMount("umount '$escOrig' 2>/dev/null; rm -f '$escOv' '$escMod' 2>/dev/null; echo OK")
        return true to "Unmounted live override & removed module file for ${origPath.substringAfterLast('/')}"
    }

    fun removeRootModule(): Pair<Boolean, String> {
        if (!DeviceCaps.canUseMiThermal()) return false to "Xiaomi device + Root required"
        RootShell.exec("rm -rf '$MODULE_DIR' /data/adb/modules/perfcat_thermal_mod 2>/dev/null")
        return true to "Removed PerfCat MI Thermal Magisk/KernelSU module"
    }

    fun restartThermalDaemons(): Pair<Boolean, String> {
        if (!DeviceCaps.canUseMiThermal()) return false to "Xiaomi device + Root required"
        val out = RootShell.exec(
            """
            FOUND=""
            for SVC in mi_thermald thermal-engine vendor.thermal-engine thermald vendor.thermal-hal-2-0 vendor.thermal-hal; do
              if getprop "init.svc.${'$'}SVC" 2>/dev/null | grep -qiE 'running|stopped'; then
                stop "${'$'}SVC" 2>/dev/null; sleep 0.2; start "${'$'}SVC" 2>/dev/null
                FOUND="${'$'}FOUND ${'$'}SVC"
              fi
            done
            echo "RESTARTED:${'$'}FOUND"
            """.trimIndent()
        )
        val restarted = out.substringAfter("RESTARTED:", "").trim()
        return if (restarted.isNotBlank()) {
            true to "Restarted: $restarted"
        } else {
            true to "No active mi_thermald/thermal-engine service matched (reboot to apply module edits)"
        }
    }

    fun readXiaomiSconfig(): Int? {
        if (!DeviceCaps.canUseMiThermal()) return null
        return RootShell.readFile(SCONFIG_NODE).trim().toIntOrNull()
    }

    fun writeXiaomiSconfig(profileId: Int): Boolean {
        if (!DeviceCaps.canUseMiThermal()) return false
        return RootShell.writeFile(SCONFIG_NODE, profileId.toString())
    }

    fun readKernelTripPoints(): List<ThermalTripPoint> {
        if (!DeviceCaps.canUseMiThermal()) return emptyList()
        val raw = RootShell.exec(
            """
            for Z in /sys/class/thermal/thermal_zone*; do
              [ -d "${'$'}Z" ] || continue
              ZN=$(basename "${'$'}Z")
              ZT=$(cat "${'$'}Z/type" 2>/dev/null | head -n 1)
              for TP in "${'$'}Z"/trip_point_*_temp; do
                [ -r "${'$'}TP" ] || continue
                IDX=$(basename "${'$'}TP" | sed -E 's/trip_point_([0-9]+)_temp/\1/')
                TV=$(cat "${'$'}TP" 2>/dev/null | head -n 1)
                TY=$(cat "${'$'}Z/trip_point_${'$'}{IDX}_type" 2>/dev/null | head -n 1)
                WR=0; [ -w "${'$'}TP" ] && WR=1
                printf '%s|%s|%s|%s|%s|%s|%s\n' "${'$'}ZN" "${'$'}ZT" "${'$'}IDX" "${'$'}TP" "${'$'}TV" "${'$'}TY" "${'$'}WR"
              done
            done | head -n 120
            """.trimIndent()
        )
        return raw.lines().mapNotNull { line ->
            val p = line.trim().split('|')
            if (p.size < 7) return@mapNotNull null
            val rawTemp = p[4].trim().toFloatOrNull() ?: return@mapNotNull null
            val tempC = if (rawTemp > 200f) rawTemp / 1000f else rawTemp
            if (tempC <= 0f || tempC > 160f) return@mapNotNull null
            ThermalTripPoint(
                zoneName = p[0],
                zoneType = p[1],
                tripIndex = p[2].toIntOrNull() ?: 0,
                tempPath = p[3],
                typePath = p[3].replace("_temp", "_type"),
                tempC = tempC,
                tripType = p[5].ifBlank { "passive" },
                writable = p[6] == "1"
            )
        }
    }

    fun writeTripPointTempC(trip: ThermalTripPoint, newTempC: Int): Pair<Boolean, String> {
        val clamped = newTempC.coerceIn(35, 115)
        val rawStr = (clamped * 1000).toString()
        val ok = RootShell.writeFile(trip.tempPath, rawStr)
        return ok to if (ok) "Set ${trip.zoneType} trip #${trip.tripIndex} -> ${clamped}°C" else "Kernel rejected write to ${trip.tempPath}"
    }
}
