package app.xo.win

import java.io.File
import java.lang.management.ManagementFactory

/**
 * X1 changes system DNS, creates a Wintun adapter and installs a WireGuard
 * tunnel service: all of it needs an elevated (administrator) process. X1
 * starts normally and, when it is not elevated, starts itself again through
 * UAC ("Run as administrator") and closes the first copy. If the user says
 * no, it keeps running and shows why the connect buttons will not work.
 */
object Elevation {
    /** High Mandatory Level: the token of an elevated administrator. */
    private const val HIGH_IL = "S-1-16-12288"
    private const val SYSTEM_IL = "S-1-16-16384"

    val isAdmin: Boolean by lazy {
        if (!Paths.isWindows) return@lazy false
        val r = Shell.run(listOf("whoami", "/groups"), 10_000)
        r.ok && (r.out.contains(HIGH_IL) || r.out.contains(SYSTEM_IL))
    }

    /**
     * The command that starts this same app again: the jpackage launcher
     * (X1.exe) when there is one, else java(w).exe with the same JVM options,
     * class path and main class (the portable zip and development runs).
     */
    fun selfCommand(args: List<String>): List<String> {
        val appPath = System.getProperty("jpackage.app-path")
        val java = ProcessHandle.current().info().command().orElse(null)
        val jvm = try { ManagementFactory.getRuntimeMXBean().inputArguments } catch (_: Exception) { emptyList() }
        return selfCommand(appPath, java, jvm, System.getProperty("java.class.path").orEmpty(), MAIN, args)
    }

    const val MAIN = "app.xo.win.MainKt"

    fun selfCommand(appPath: String?, javaCmd: String?, jvmArgs: List<String>, classPath: String, main: String, args: List<String>): List<String> {
        if (!appPath.isNullOrBlank() && File(appPath).name.endsWith(".exe", true)) return listOf(appPath) + args
        val java = javaCmd ?: "javaw.exe"
        // agent/debug options of a development run are not worth carrying over
        val keep = jvmArgs.filterNot { it.startsWith("-agentlib") || it.startsWith("-javaagent") || it.startsWith("-Xdebug") }
        return listOf(java) + keep + listOf("-cp", classPath, main) + args
    }

    /**
     * PowerShell that starts [cmd] elevated. Start-Process joins
     * -ArgumentList with spaces as it is, so arguments with spaces get their
     * own double quotes; each piece is a PowerShell single-quoted literal.
     */
    fun startElevatedScript(cmd: List<String>): String {
        val file = Shell.psq(cmd.first())
        val args = cmd.drop(1).map { a -> Shell.psq(if (a.isEmpty() || a.any { it == ' ' || it == '\t' }) "\"" + a.replace("\"", "\\\"") + "\"" else a) }
        val argList = if (args.isEmpty()) "" else " -ArgumentList " + args.joinToString(",")
        return "Start-Process -FilePath $file$argList -Verb RunAs"
    }

    /** Asks UAC for an elevated copy of X1. True when it was started (the user said yes). */
    fun relaunchElevated(args: List<String>): Boolean {
        if (!Paths.isWindows) return false
        return Shell.ps(startElevatedScript(selfCommand(args)), 120_000).ok
    }
}
