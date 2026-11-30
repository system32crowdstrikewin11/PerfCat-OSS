package com.perfcat.app

import android.app.Application
import android.os.Build
import org.lsposed.hiddenapibypass.HiddenApiBypass
import com.perfcat.app.data.PrefsStore
import com.perfcat.app.data.SessionRecorder
import com.perfcat.app.data.TelemetryRepository
import com.perfcat.app.root.NativeBridge
import com.perfcat.app.root.ShizukuBridge

class PerfCatApp : Application() {
    lateinit var prefs: PrefsStore
        private set
    lateinit var recorder: SessionRecorder
        private set
    lateinit var repository: TelemetryRepository
        private set

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try { HiddenApiBypass.addHiddenApiExemptions("") } catch (_: Throwable) {}
        }
        instance = this
        NativeBridge.init(applicationInfo.nativeLibraryDir)
        prefs = PrefsStore(this)
        ShizukuBridge.init(this)
        recorder = SessionRecorder(this)
        repository = TelemetryRepository(this, prefs, recorder)
    }

    companion object {
        lateinit var instance: PerfCatApp
            private set
    }
}
