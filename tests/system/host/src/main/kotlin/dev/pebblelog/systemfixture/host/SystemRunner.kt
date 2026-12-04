package dev.pebblelog.systemfixture.host

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.Process
import dev.pebblelog.system.SystemLogs

class SystemRunner : Instrumentation() {
    private lateinit var expected: String
    private var tag: String? = null
    private var mode: String? = null
    override fun onCreate(arguments: Bundle) {
        super.onCreate(arguments)
        expected = requireNotNull(arguments.getString("expected"))
        tag = arguments.getString("tag")
        mode = arguments.getString("mode")
        start()
    }

    override fun onStart() {
        val report = Bundle()
        try {
            check(Process.myUid() >= 10000)
            val actual = SystemLogs.inspect(targetContext)
            check(actual.name == expected) { actual.toString() }
            tag?.let {
                require(it.matches(Regex("PbS[0-9a-f]{12}")))
                val check = CaptureChecks(this, it)
                report.putString("capture", when (mode) {
                    "live" -> check.liveRevoke()
                    "after" -> check.afterRevoke()
                    else -> check.run(expected == "GRANTED_UNCONFIRMED")
                })
            }
            report.putString("system", expected)
            finish(Activity.RESULT_OK, report)
        } catch (ex: Throwable) {
            report.putString("system", ex.stackTraceToString().take(1600))
            finish(Activity.RESULT_CANCELED, report)
        }
    }
}
