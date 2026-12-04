package dev.pebblelog.sample

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.system.Os
import android.system.OsConstants
import android.util.Log
import android.widget.TextView
import dev.pebblelog.Log as ProductLog
import dev.pebblelog.PebbleLog
import dev.pebblelog.internal.NativeSmoke

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val before = ProductLog.d("Sample", "before init")
        val init = PebbleLog.init(this, PebbleLog.Config.Builder().build())
        val kotlinWrite = ProductLog.d("Sample", "Kotlin")
        val javaInit = JavaInteropProbe.initialize(this)
        val javaWrite = JavaInteropProbe.write("Sample", "Java")
        val invalid = JavaInteropProbe.write(null, "invalid tag")
        val ingress = "pre=$before init=$init javaInit=$javaInit kotlin=$kotlinWrite java=$javaWrite invalid=$invalid"
        Log.i("PebbleLogIngress", ingress)
        val result = try {
            val build = NativeSmoke.buildInfo()
            val pageSize = NativeSmoke.pageSize()
            val kotlinResult = NativeSmoke.subtract(3, 8)
            val javaResult = JavaInteropProbe.subtract(Int.MAX_VALUE, -1)
            val passed = Build.SUPPORTED_ABIS.any { build == "C++17/$it" } &&
                pageSize > 0 && pageSize == Os.sysconf(OsConstants._SC_PAGESIZE) &&
                kotlinResult == -5L && javaResult == 2147483648L
            val status = if (passed) "PASS" else "FAIL"
            "$status build=$build pageSize=$pageSize kotlin=$kotlinResult java=$javaResult"
        } catch (error: LinkageError) {
            "FAIL ${error.javaClass.simpleName}: ${error.message}"
        }
        Log.i("PebbleLogSmoke", result)
        setContentView(TextView(this).apply { text = "$result\n$ingress" })
    }
}
