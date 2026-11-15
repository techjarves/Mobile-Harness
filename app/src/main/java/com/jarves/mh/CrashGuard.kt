package com.jarves.mh

import android.content.Context
import android.os.SystemClock
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Detects a start-up crash loop or a launch that never becomes usable (#85) so the app can
 * show a recovery screen instead of a white window on every launch.
 *
 * Counters live in their own SharedPreferences file and are written with commit() because the
 * process may die right after.
 */
object CrashGuard {
    private const val PREFS = "crash_guard"
    private const val KEY_CRASH_TIMES = "crash_times"
    private const val KEY_UNHEALTHY_LAUNCHES = "unhealthy_launches"
    private const val KEY_FIRST_UNHEALTHY_AT = "first_unhealthy_at"
    private const val UNHEALTHY_WINDOW_MILLIS = 30 * 60_000L
    private const val CRASH_FILE = "last_crash.txt"
    private const val CRASH_WINDOW_MILLIS = 10 * 60_000L
    private const val CRASHES_BEFORE_RECOVERY = 2
    private const val UNHEALTHY_LAUNCHES_BEFORE_RECOVERY = 3

    /** How long the main UI must stay up before the launch counts as healthy. */
    const val HEALTHY_AFTER_MILLIS = 8_000L

    @Volatile private var installed = false

    fun install(context: Context) {
        if (installed) return
        installed = true
        val appContext = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { recordCrash(appContext, thread, error) }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Call at the start of every Activity launch, before any heavy work. */
    fun onLaunch(context: Context) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val count = prefs.getInt(KEY_UNHEALTHY_LAUNCHES, 0)
        val firstAt = prefs.getLong(KEY_FIRST_UNHEALTHY_AT, 0L)
        // Only launches that fail close together count; occasional quick open/close does not.
        val fresh = count == 0 || now - firstAt > UNHEALTHY_WINDOW_MILLIS
        prefs.edit()
            .putInt(KEY_UNHEALTHY_LAUNCHES, if (fresh) 1 else count + 1)
            .putLong(KEY_FIRST_UNHEALTHY_AT, if (fresh) now else firstAt)
            .commit()
    }

    /** Call once the main UI has been usable for [HEALTHY_AFTER_MILLIS]. */
    fun markHealthy(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_UNHEALTHY_LAUNCHES, 0)
            .putString(KEY_CRASH_TIMES, "")
            .apply()
    }

    fun shouldShowRecovery(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val recentCrashes = crashTimes(prefs.getString(KEY_CRASH_TIMES, "")).count { now - it < CRASH_WINDOW_MILLIS }
        // onLaunch() has already counted the current launch.
        val unhealthy = prefs.getInt(KEY_UNHEALTHY_LAUNCHES, 0) - 1
        return recentCrashes >= CRASHES_BEFORE_RECOVERY || unhealthy >= UNHEALTHY_LAUNCHES_BEFORE_RECOVERY
    }

    fun lastCrashReport(context: Context): String? =
        File(context.filesDir, CRASH_FILE).takeIf(File::isFile)?.readText()?.takeIf(String::isNotBlank)

    /**
     * Moves saved chat transcripts aside without deleting them, so a transcript that breaks
     * start-up can no longer load. Projects, workspace files and keys stay untouched.
     */
    fun quarantineChats(context: Context): File? {
        val chats = File(context.filesDir, "chats")
        if (!chats.isDirectory) return null
        val target = File(context.filesDir, "chats.recovered-${System.currentTimeMillis()}")
        return if (chats.renameTo(target)) target else null
    }

    private fun recordCrash(context: Context, thread: Thread, error: Throwable) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val times = (crashTimes(prefs.getString(KEY_CRASH_TIMES, "")) + now)
            .filter { now - it < CRASH_WINDOW_MILLIS }
            .takeLast(10)
        prefs.edit().putString(KEY_CRASH_TIMES, times.joinToString(",")).commit()
        val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        val report = buildString {
            appendLine("Mobile Harness ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}, ${BuildConfig.APP_VARIANT})")
            appendLine("Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}), ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
            appendLine("Thread: ${thread.name}, uptime ${SystemClock.uptimeMillis() / 1000}s")
            appendLine()
            append(trace.take(24_000))
        }
        File(context.filesDir, CRASH_FILE).writeText(report)
    }

    private fun crashTimes(raw: String?): List<Long> =
        raw.orEmpty().split(',').mapNotNull { it.trim().toLongOrNull() }
}
