package app.xo

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import app.xo.dns.Saved
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Crash catcher. A Java/Kotlin crash in any of X1's processes is written to
 * filesDir/last_crash.txt; a native crash (which the JVM never sees, e.g. inside
 * a Go library) is read back from Android's exit records (Android 11+) on the
 * next start. Either way the next launch shows it with a copy button.
 */
object Crash {
    private const val FILE = "last_crash.txt"

    fun install(ctx: Context, process: String) {
        val app = ctx.applicationContext
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                val sw = StringWriter()
                e.printStackTrace(PrintWriter(sw))
                File(app.filesDir, FILE).writeText(header(app, process) + "thread: ${t.name}\n\n" + sw)
            } catch (_: Throwable) {}
            prev?.uncaughtException(t, e)
        }
    }

    /** What the user was doing, written before each connect so a native crash report says it. */
    fun mark(ctx: Context, what: String) {
        try { Saved.prefs(ctx).edit().putString("crash_mark", "$what @ ${stamp(System.currentTimeMillis())}").commit() } catch (_: Exception) {}
    }

    /** The report to show once at start-up, or null. Clears it. */
    fun take(ctx: Context): String? {
        val f = File(ctx.filesDir, FILE)
        val java = try { if (f.exists()) f.readText().also { f.delete() } else null } catch (_: Exception) { null }
        val native = nativeExit(ctx)
        return listOfNotNull(java, native).joinToString("\n\n----\n\n").ifBlank { null }
    }

    private fun nativeExit(ctx: Context): String? {
        if (Build.VERSION.SDK_INT < 30) return null
        return try {
            val p = Saved.prefs(ctx)
            val first = !p.contains("crash_seen")
            val seen = p.getLong("crash_seen", 0L)
            val am = ctx.getSystemService(ActivityManager::class.java)
            val exits = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 10)
            val newest = exits.maxOfOrNull { it.timestamp } ?: 0L
            if (first) { p.edit().putLong("crash_seen", newest).apply(); return null } // first run of 0.4.1: old history is not ours to report
            val bad = exits.filter { it.timestamp > seen && it.reason == ApplicationExitInfo.REASON_CRASH_NATIVE }
            p.edit().putLong("crash_seen", maxOf(seen, newest)).apply()
            if (bad.isEmpty()) return null
            val mark = p.getString("crash_mark", "") ?: ""
            bad.joinToString("\n\n") { e ->
                buildString {
                    append(header(ctx, e.processName))
                    append("native crash at ${stamp(e.timestamp)}\n")
                    append("description: ${e.description ?: "-"}\n")
                    if (mark.isNotEmpty()) append("last action: $mark\n")
                    // the tombstone is protobuf; its readable strings (frames, libraries, signal) are enough to see where
                    val trace = try { e.traceInputStream?.use { it.readBytes() } } catch (_: Exception) { null }
                    if (trace != null) append("\n").append(strings(trace))
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun strings(b: ByteArray): String {
        val out = StringBuilder()
        val cur = StringBuilder()
        for (x in b) {
            val c = x.toInt() and 0xff
            if (c in 0x20..0x7e) cur.append(c.toChar()) else {
                if (cur.length >= 6) out.append(cur).append('\n')
                cur.setLength(0)
            }
            if (out.length > 12_000) break
        }
        if (cur.length >= 6) out.append(cur)
        return out.toString()
    }

    private fun header(ctx: Context, process: String): String {
        val v = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (_: Exception) { "?" }
        return "X1 $v · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) · ${Build.MANUFACTURER} ${Build.MODEL}\n" +
            "process: $process · ${stamp(System.currentTimeMillis())}\n"
    }

    private fun stamp(t: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(t))
}
