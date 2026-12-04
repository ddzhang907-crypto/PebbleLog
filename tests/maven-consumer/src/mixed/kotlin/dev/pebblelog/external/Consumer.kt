package dev.pebblelog.external

import android.content.Context
import dev.pebblelog.Log
import dev.pebblelog.system.SystemLogs

internal object Consumer {
    @JvmStatic external fun writeNative(): Int
    @JvmStatic fun write(app: Context): Int {
        check(SystemLogs.inspect(app) in setOf(SystemLogs.Access.NOT_DECLARED, SystemLogs.Access.UNSUPPORTED_PLATFORM))
        check(Log.i("External", "kotlin") > 0)
        System.loadLibrary("external")
        check(writeNative() == 0)
        return 2
    }
}
