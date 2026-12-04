package dev.pebblelog

import android.os.Build
import dev.pebblelog.internal.NativeBridge

/** Optional process-wide Android liblog receiver. The host owns coordination with other loggers. */
object LogcatHook {
    enum class Status { DISABLED, INSTALLED, UNSUPPORTED, UNAVAILABLE }

    @Volatile private var status = Status.DISABLED
    private var authorized = false

    @JvmStatic fun getStatus(): Status = status

    @JvmStatic @Synchronized fun setEnabled(enabled: Boolean): Status {
        if (!authorized) return Status.DISABLED
        status = when {
            Build.VERSION.SDK_INT < 30 -> if (enabled) Status.UNSUPPORTED else Status.DISABLED
            else -> try {
                if (!NativeBridge.nativeHookEnabled(enabled)) Status.UNAVAILABLE
                else if (enabled) Status.INSTALLED else Status.DISABLED
            } catch (_: LinkageError) { Status.UNAVAILABLE }
        }
        return status
    }

    @Synchronized internal fun start(optIn: Boolean) {
        authorized = optIn
        if (optIn) setEnabled(true)
    }

    @Synchronized internal fun stop() {
        if (authorized) setEnabled(false)
        authorized = false
        status = Status.DISABLED
    }
}
