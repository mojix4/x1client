package app.xo.win

import java.io.File
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Runs Windows tools (netsh, ipconfig, sc, schtasks, PowerShell) and collects their output. */
object Shell {
    class Result(val code: Int, val out: String) {
        val ok get() = code == 0
        override fun toString() = "exit $code: ${out.trim().take(400)}"
    }

    fun run(cmd: List<String>, timeoutMs: Long = 30_000, dir: File? = null, stdin: String? = null): Result = try {
        val pb = ProcessBuilder(cmd).redirectErrorStream(true)
        if (dir != null) pb.directory(dir)
        val p = pb.start()
        if (stdin != null) p.outputStream.use { it.write(stdin.toByteArray(Charsets.UTF_8)) } else p.outputStream.close()
        val buf = StringBuilder()
        val reader = Thread {
            try { p.inputStream.bufferedReader(Charsets.UTF_8).use { r -> buf.append(r.readText()) } } catch (_: Exception) {}
        }.apply { isDaemon = true; start() }
        if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            p.destroyForcibly()
            Result(-2, "timeout: ${cmd.firstOrNull()}")
        } else {
            reader.join(2000)
            Result(p.exitValue(), synchronized(buf) { buf.toString() })
        }
    } catch (e: Exception) {
        Result(-1, e.message ?: e.javaClass.simpleName)
    }

    /**
     * A PowerShell script, passed as -EncodedCommand (no quoting problems).
     * Output is forced to UTF-8 so adapter names in Persian come through.
     */
    fun ps(script: String, timeoutMs: Long = 30_000): Result {
        val full = "\$ProgressPreference='SilentlyContinue'\n[Console]::OutputEncoding=[System.Text.Encoding]::UTF8\n$script"
        val enc = Base64.getEncoder().encodeToString(full.toByteArray(Charsets.UTF_16LE))
        return run(listOf("powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-EncodedCommand", enc), timeoutMs)
    }

    /** A PowerShell single-quoted literal. */
    fun psq(s: String) = "'" + s.replace("'", "''") + "'"
}
