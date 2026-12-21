package app.xo.win

import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Crash catcher: an uncaught exception on any thread is written to
 * %APPDATA%\X1\last_crash.txt (with the last action and Xray's last log lines),
 * and the next start shows it with a copy button, like the Android app.
 */
object Crash {
    private val file get() = File(Paths.data, "last_crash.txt")

    fun install() {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            write("thread: ${t.name}", e)
            prev?.uncaughtException(t, e)
        }
    }

    fun write(where: String, e: Throwable) {
        try {
            val sw = StringWriter()
            e.printStackTrace(PrintWriter(sw))
            val xray = XrayWin.log().takeLast(3000)
            file.writeText(header() + "$where\n" + mark().let { if (it.isNotEmpty()) "last action: $it\n" else "" } + "\n" + sw +
                if (xray.isNotBlank()) "\n---- xray ----\n$xray\n" else "")
        } catch (_: Throwable) {}
    }

    /** What the user was doing, so a report says it. */
    fun mark(what: String) = try { Prefs.app.putString("crash_mark", "$what @ ${stamp(System.currentTimeMillis())}") } catch (_: Exception) {}

    private fun mark(): String = try { Prefs.app.getString("crash_mark") } catch (_: Exception) { "" }

    /** The report to show once at start-up, or null. Clears it. */
    fun take(): String? = try { if (file.exists()) file.readText().also { file.delete() }.ifBlank { null } else null } catch (_: Exception) { null }

    fun header(): String =
        "X1 ${Version.NAME} (Windows) · ${System.getProperty("os.name")} ${System.getProperty("os.version")} ${System.getProperty("os.arch")} · Java ${System.getProperty("java.version")}\n" +
            "admin: ${Elevation.isAdmin} · ${stamp(System.currentTimeMillis())}\n"

    private fun stamp(t: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(t))
}
