package dev.pebblelog.systemfixture.host

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.Process
import dev.pebblelog.system.SystemLogs

class SystemRunner : Instrumentation() {
    private lateinit var expected: String
    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        expected = requireNotNull(arguments.getString("expected"))
        start()
    }

    override fun onStart() {
        val report = Bundle()
        try {
            check(Process.myUid() >= 10000)
            val actual = SystemLogs.inspect(targetContext)
            check(actual.name == expected) { actual.toString() }
            report.putString("system", expected)
            finish(Activity.RESULT_OK, report)
        } catch (ex: Throwable) {
            report.putString("system", ex.stackTraceToString().take(1600))
            finish(Activity.RESULT_CANCELED, report)
        }
    }
}
