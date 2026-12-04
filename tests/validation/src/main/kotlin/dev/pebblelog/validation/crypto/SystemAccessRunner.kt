package dev.pebblelog.validation.crypto

import android.app.Activity
import android.app.Instrumentation
import android.os.Build
import android.os.Bundle
import dev.pebblelog.system.SystemLogs

class SystemAccessRunner : Instrumentation() {
    override fun onCreate(arguments: Bundle) { super.onCreate(arguments); start() }
    override fun onStart() {
        val expected = if (Build.VERSION.SDK_INT < 26) SystemLogs.Access.UNSUPPORTED_PLATFORM else SystemLogs.Access.NOT_DECLARED
        val actual = SystemLogs.inspect(targetContext)
        val ok = actual == expected
        finish(if (ok) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply {
            putString("access", if (ok) "PASS" else actual.toString())
        })
    }
}
