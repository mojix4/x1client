package app.xo

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.system.Os
import android.system.OsConstants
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

    /**
     * 0.4.5: points this process's stderr (fd 2) at filesDir/vpn-stderr.txt, so
     * the text Go prints when it panics or aborts survives the crash. [fresh]
     * starts a new file (the previous one is kept as vpn-stderr.prev.txt for
     * the report); otherwise the same file is attached again, which is needed
     * after the Go library loads, since gomobile sends stderr to logcat.
     */
    fun captureStderr(ctx: Context, fresh: Boolean = true) {
        try {
            val dir = ctx.filesDir
            val cur = File(dir, app.xo.xray.XrayIpc.STDERR_FILE)
            if (fresh && cur.length() > 0) cur.renameTo(File(dir, app.xo.xray.XrayIpc.STDERR_PREV))
            var flags = OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_APPEND
            if (fresh) flags = flags or OsConstants.O_TRUNC
            val fd = Os.open(cur.path, flags, 384 /* 0600 */)
            try {
                val line = (if (fresh) "== X1 :vpn pid ${android.os.Process.myPid()} started ${stamp(System.currentTimeMillis())}\n"
                    else "== Go core loaded ${stamp(System.currentTimeMillis())}\n").toByteArray()
                Os.write(fd, line, 0, line.size)
                Os.dup2(fd, 2)
            } finally {
                Os.close(fd)
            }
        } catch (_: Throwable) {}
    }

    /**
     * Which stderr file belongs to a crash at [crashAt]: the one written last
     * before it (a little slack for clocks). [files] are (text, lastModified).
     */
    fun pickStderr(files: List<Pair<String, Long>>, crashAt: Long): String? =
        files.filter { it.second in 1..(crashAt + 10_000) && it.first.isNotBlank() }.maxByOrNull { it.second }?.first

    /** The end of a long text, cut at a line start. */
    fun tail(text: String, max: Int = 4000): String {
        if (text.length <= max) return text
        val t = text.substring(text.length - max)
        val nl = t.indexOf('\n')
        return "…\n" + if (nl in 0 until t.length - 1) t.substring(nl + 1) else t
    }

    private fun stderrFor(ctx: Context, crashAt: Long): String? = try {
        val dir = ctx.filesDir
        val files = listOf(app.xo.xray.XrayIpc.STDERR_FILE, app.xo.xray.XrayIpc.STDERR_PREV).map { File(dir, it) }
            .filter { it.exists() }.map { f -> (if (f.length() > 256_000) f.readText().takeLast(64_000) else f.readText()) to f.lastModified() }
        pickStderr(files, crashAt)?.let { tail(it) }
    } catch (_: Throwable) { null }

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
            val bad = exits.filter { e ->
                e.timestamp > seen && (e.reason == ApplicationExitInfo.REASON_CRASH_NATIVE ||
                    // a Go panic / fatal error prints to stderr and exits with code 2: not a "native crash" to Android
                    (e.processName.endsWith(":vpn") && e.reason == ApplicationExitInfo.REASON_EXIT_SELF && e.status != 0))
            }
            p.edit().putLong("crash_seen", maxOf(seen, newest)).apply()
            if (bad.isEmpty()) return null
            val mark = p.getString("crash_mark", "") ?: ""
            bad.joinToString("\n\n") { e ->
                buildString {
                    append(header(ctx, e.processName))
                    append(if (e.reason == ApplicationExitInfo.REASON_CRASH_NATIVE) "native crash at ${stamp(e.timestamp)}\n"
                        else "process exited (code ${e.status}) at ${stamp(e.timestamp)}\n")
                    append("description: ${e.description ?: "-"}\n")
                    if (mark.isNotEmpty()) append("last action: $mark\n")
                    // the tombstone is protobuf; its readable strings (frames, libraries, signal) are enough to see where
                    val trace = try { e.traceInputStream?.use { it.readBytes() } } catch (_: Exception) { null }
                    if (trace != null) append("\n").append(strings(trace))
                    // 0.4.5: Go's own words (panic / fatal error), from the ":vpn" process's stderr
                    if (e.processName.endsWith(":vpn")) stderrFor(ctx, e.timestamp)?.let {
                        append("\n\n--- stderr (:vpn) ---\n").append(it)
                    }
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
