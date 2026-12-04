package dev.pebblelog.system

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

/** Capabilities of this app installation. A platform grant still requires a live scoped read. */
object SystemLogs {
    enum class Access { UNSUPPORTED_PLATFORM, NOT_DECLARED, DENIED, GRANTED_UNCONFIRMED, UNAVAILABLE }

    @JvmStatic fun inspect(context: Context): Access {
        if (Build.VERSION.SDK_INT < 26) return Access.UNSUPPORTED_PLATFORM
        val app = context.applicationContext
        return try {
            @Suppress("DEPRECATION")
            val declared = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS)
                .requestedPermissions.orEmpty()
            when {
                Manifest.permission.READ_LOGS !in declared -> Access.NOT_DECLARED
                app.checkSelfPermission(Manifest.permission.READ_LOGS) != PackageManager.PERMISSION_GRANTED -> Access.DENIED
                else -> Access.GRANTED_UNCONFIRMED
            }
        } catch (_: PackageManager.NameNotFoundException) { Access.UNAVAILABLE }
          catch (_: SecurityException) { Access.UNAVAILABLE }
    }
}
