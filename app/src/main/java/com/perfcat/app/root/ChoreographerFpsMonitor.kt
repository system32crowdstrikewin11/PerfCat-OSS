package com.perfcat.app.root

import android.os.Handler
import android.os.Looper
import android.view.Choreographer

/**
 * Lightweight zero-privilege Choreographer FPS monitor for Basic Mode (no Root / no Shizuku).
 * Measures live display/UI VSync cadence on the main looper every 500ms with minimal overhead.
 */
object ChoreographerFpsMonitor {
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile private var running = false
    @Volatile private var maxHz = 120f
    @Volatile private var callbackListener: ((fps: Float, frameTimeMs: Float) -> Unit)? = null

    private var frameCount = 0
    private var windowStartNs = 0L
    private var prevFrameNs = 0L
    private var peakFrameTimeMs = 0f

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            if (windowStartNs == 0L) {
                windowStartNs = frameTimeNanos
                prevFrameNs = frameTimeNanos
                frameCount = 0
                peakFrameTimeMs = 0f
                Choreographer.getInstance().postFrameCallback(this)
                return
            }

            frameCount++
            if (prevFrameNs > 0L && frameTimeNanos > prevFrameNs) {
                val dtMs = (frameTimeNanos - prevFrameNs) / 1_000_000f
                if (dtMs in 1f..500f && dtMs > peakFrameTimeMs) {
                    peakFrameTimeMs = dtMs
                }
            }
            prevFrameNs = frameTimeNanos

            val elapsedNs = frameTimeNanos - windowStartNs
            if (elapsedNs >= 1_000_000_000L) {
                val cap = maxHz + 1.0f
                val fps = ((frameCount * 1_000_000_000.0) / elapsedNs).toFloat().coerceIn(0f, cap)
                val ft = if (peakFrameTimeMs > 0.5f) peakFrameTimeMs else if (fps > 0.5f) 1000f / fps else 0f
                frameCount = 0
                windowStartNs = frameTimeNanos
                peakFrameTimeMs = 0f
                callbackListener?.invoke(fps, ft)
            }

            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    fun start(maxDisplayHz: Float, onSample: (fps: Float, frameTimeMs: Float) -> Unit) {
        maxHz = maxDisplayHz.coerceIn(30f, 165f)
        callbackListener = onSample
        if (running) return
        running = true
        mainHandler.post {
            if (!running) return@post
            frameCount = 0
            windowStartNs = 0L
            prevFrameNs = 0L
            peakFrameTimeMs = 0f
            try {
                Choreographer.getInstance().postFrameCallback(frameCallback)
            } catch (_: Throwable) {
                running = false
            }
        }
    }

    fun updateMaxHz(hz: Float) {
        maxHz = hz.coerceIn(30f, 165f)
    }

    fun stop() {
        if (!running) return
        running = false
        callbackListener = null
        mainHandler.post {
            try {
                Choreographer.getInstance().removeFrameCallback(frameCallback)
            } catch (_: Throwable) {}
            frameCount = 0
            windowStartNs = 0L
            prevFrameNs = 0L
            peakFrameTimeMs = 0f
        }
    }
}
