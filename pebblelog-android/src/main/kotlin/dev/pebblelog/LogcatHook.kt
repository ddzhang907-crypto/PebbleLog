package dev.pebblelog

import android.os.Build
import dev.pebblelog.internal.NativeBridge

/** Optional process-wide Android liblog receiver. The host owns coordination with other loggers. */
object LogcatHook {
    enum class Status { DISABLED, INSTALLED, UNSUPPORTED, UNAVAILABLE }

    enum class Probe { OBSERVED, NOT_OBSERVED, DISABLED, UNSUPPORTED, UNAVAILABLE }

    /** Sends a fixed, non-persistent Java Log marker through this thread's platform logger. */
    @JvmStatic @Synchronized fun probe(): Probe {
        when (status) {
            Status.DISABLED -> return Probe.DISABLED
            Status.UNSUPPORTED -> return Probe.UNSUPPORTED
            Status.UNAVAILABLE -> return Probe.UNAVAILABLE
            Status.INSTALLED -> Unit
        }
        return try {
            NativeBridge.nativeHookProbe(true)
            val observed: Boolean
            try { android.util.Log.i("PebbleLogProbe", "availability") }
            finally { observed = NativeBridge.nativeHookProbe(false) }
            if (observed) Probe.OBSERVED else Probe.NOT_OBSERVED
        } catch (_: LinkageError) { Probe.UNAVAILABLE }
    }

    data class Statistics(val accepted: Long, val filtered: Long, val dropped: Long,
                          val skipped: Long, val invalid: Long, val truncated: Long)

    /** Process-lifetime counts. Dropped includes a busy or unavailable private writer. */
    @JvmStatic fun getStatistics(): Statistics? = try {
        val v = NativeBridge.nativeHookStats()
        Statistics(v[0], v[1], v[2], v[3], v[4], v[5])
    } catch (_: LinkageError) { null }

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
