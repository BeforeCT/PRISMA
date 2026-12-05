package app.lite.container

import android.app.Application
import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        // A full restore is swapped in here, before the database or WebView is opened.
        // It must never stop the app from starting: a failure here would repeat on every launch.
        try {
            Backup.applyStaged(this)
        } catch (e: Exception) {
            CrashLog.write(this, e, "restore")
        }
        // Page caches are kept under the ceiling the user chose, before WebView has any of them open.
        try {
            Storage.atStart(this)
        } catch (e: Exception) {
            CrashLog.write(this, e, "storage")
        }
    }
}

/**
 * Keeps the report of the last crash so the user can send it on. The app has no
 * network reporting; the report stays on the device until the user copies it.
 *
 * Only Java/Kotlin crashes are seen here. A crash inside the native core or
 * inside WebView's own process ends the app without passing through this.
 */
object CrashLog {
    private const val MAX = 16_000

    private fun file(ctx: Context) = File(ctx.filesDir, "last-crash.txt")

    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                write(app, error, thread.name)
            } catch (_: Throwable) {
                // Nothing more can be done; let the system handle the crash.
            }
            previous?.uncaughtException(thread, error)
        }
    }

    fun write(ctx: Context, error: Throwable, where: String) {
        val version = try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName
        } catch (_: Exception) {
            "?"
        }
        val head = "Prisma $version · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}\n$where\n"
        file(ctx).writeText((head + Log.getStackTraceString(error)).take(MAX))
    }

    /** The stored report, if any. It is removed, so it is shown once. */
    fun take(ctx: Context): String? {
        val f = file(ctx)
        if (!f.isFile) return null
        return try {
            f.readText().ifBlank { null }
        } catch (_: Exception) {
            null
        } finally {
            f.delete()
        }
    }
}
