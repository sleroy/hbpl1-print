package io.github.sleroy.hbpl1print

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * App-wide diagnostic log: a [RotatingLog] in files/logs (at most 512 KB on
 * disk) mirrored to logcat. Users can share it from the setup screen.
 */
object Diag {
    private const val TAG = "Hbpl1Print"
    @Volatile private var log: RotatingLog? = null

    fun init(ctx: Context) {
        if (log == null) log = RotatingLog(File(ctx.filesDir, "logs"))
    }

    fun i(msg: String) = write('I', msg, null)
    fun w(msg: String, t: Throwable? = null) = write('W', msg, t)
    fun e(msg: String, t: Throwable? = null) = write('E', msg, t)

    val sink = LogSink { level, msg -> write(level, msg, null) }

    private fun write(level: Char, msg: String, t: Throwable?) {
        when (level) {
            'E' -> Log.e(TAG, msg, t)
            'W' -> Log.w(TAG, msg, t)
            else -> Log.i(TAG, msg, t)
        }
        log?.append(level, TAG, msg, t)
    }

    /** Device/app summary + recent process exits + the log, as one text. */
    fun report(ctx: Context): String = buildString {
        val pkg = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mem = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val exe = Hbpl1PrintService.encoderExecutable(ctx)
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
        appendLine("HBPL1 Print diagnostic report — ${fmt.format(Date())}")
        @Suppress("DEPRECATION")
        val code = if (Build.VERSION.SDK_INT >= 28) pkg.longVersionCode else pkg.versionCode.toLong()
        appendLine("app ${pkg.versionName} ($code)")
        appendLine("device ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}), Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}")
        appendLine("abis ${Build.SUPPORTED_ABIS.joinToString()}")
        appendLine("memory total ${mem.totalMem shr 20} MB, available ${mem.availMem shr 20} MB, low=${mem.lowMemory}, app heap limit ${Runtime.getRuntime().maxMemory() shr 20} MB")
        appendLine("encoder $exe exists=${exe.isFile} size=${exe.length()} exec=${exe.canExecute()}")
        appendLine("print services: enabled=${Settings.Secure.getString(ctx.contentResolver, "enabled_print_services")} disabled=${Settings.Secure.getString(ctx.contentResolver, "disabled_print_services")}")
        appendLine("saved printers: ${PrinterStore(ctx).all().joinToString { "${it.name}@${it.localId}" }.ifEmpty { "none" }}")
        appendLine("default paper: ${PrinterStore(ctx).paperDefault}, locale ${java.util.Locale.getDefault()}")
        if (Build.VERSION.SDK_INT >= 30) {
            appendLine("recent process exits:")
            am.getHistoricalProcessExitReasons(ctx.packageName, 0, 8).forEach { x ->
                appendLine("  ${fmt.format(Date(x.timestamp))} ${exitReason(x.reason)} status=${x.status} importance=${x.importance} pss=${x.pss shr 10}MB rss=${x.rss shr 10}MB ${x.description ?: ""}")
            }
        }
        appendLine("---- log ----")
        append(log?.readAll() ?: "(log not initialised)")
    }

    private fun exitReason(r: Int) = when (r) {
        ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        ApplicationExitInfo.REASON_CRASH -> "CRASH"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        ApplicationExitInfo.REASON_ANR -> "ANR"
        ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        ApplicationExitInfo.REASON_OTHER -> "OTHER"
        ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        16 -> "PACKAGE_UPDATED"
        14 -> "FREEZER"
        15 -> "PACKAGE_STATE_CHANGE"
        else -> "reason=$r"
    }
}

class Hbpl1App : Application() {
    override fun onCreate() {
        super.onCreate()
        Diag.init(this)
        Diag.i("process start: app ${packageManager.getPackageInfo(packageName, 0).versionName}, " +
            "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}")
        if (Build.VERSION.SDK_INT >= 30) {
            val am = getSystemService(ACTIVITY_SERVICE) as ActivityManager
            am.getHistoricalProcessExitReasons(packageName, 0, 1).firstOrNull()?.let {
                Diag.i("previous process exit: reason=${it.reason} status=${it.status} " +
                    "importance=${it.importance} rss=${it.rss shr 10}MB ${it.description ?: ""}")
            }
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            Diag.e("uncaught exception in thread ${t.name}", e)
            previous?.uncaughtException(t, e)
        }
    }
}
