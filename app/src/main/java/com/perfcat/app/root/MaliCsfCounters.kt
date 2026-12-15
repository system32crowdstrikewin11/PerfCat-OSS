package com.perfcat.app.root

data class MaliCsfSample(
    val loadPct: Int,
    val curMhz: Int,
    val maxMhz: Int
)

/**
 * Unprivileged Arm Mali CSF GPU telemetry reader (/dev/mali0 via libperfcat_mali.so).
 * Safely no-ops on non-Mali and pre-CSF Job-Manager GPUs.
 */
object MaliCsfCounters {
    @Volatile private var loaded = false
    @Volatile private var attempted = false
    @Volatile private var handle = 0L
    private val buf = IntArray(3)

    private fun ensureOpen(): Boolean {
        if (handle != 0L) return true
        if (attempted) return false
        attempted = true
        return try {
            if (!loaded) {
                System.loadLibrary("perfcat_mali")
                loaded = true
            }
            handle = nativeOpen()
            handle != 0L
        } catch (_: Throwable) {
            false
        }
    }

    @Synchronized
    fun sample(): MaliCsfSample? {
        if (!ensureOpen()) return null
        if (!nativeSample(handle, buf)) return null
        return MaliCsfSample(
            loadPct = buf[0],
            curMhz = buf[1],
            maxMhz = buf[2]
        )
    }

    @Synchronized
    fun close() {
        if (handle != 0L) {
            try { nativeClose(handle) } catch (_: Throwable) {}
            handle = 0L
        }
    }

    @JvmStatic private external fun nativeOpen(): Long
    @JvmStatic private external fun nativeSample(ptr: Long, out: IntArray): Boolean
    @JvmStatic private external fun nativeClose(ptr: Long)
}
