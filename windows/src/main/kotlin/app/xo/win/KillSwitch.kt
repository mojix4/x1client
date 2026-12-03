package app.xo.win

import app.xo.xray.XrayConfig
import java.io.File
import java.io.Writer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * X1's kill switch: WFP filters (resources x1/guard.cs, run by guard.ps1 in a
 * PowerShell child process) that let traffic out only through the VPN
 * adapter's own addresses, xray.exe, loopback, DHCP and (optionally) the local
 * network. Unlike Xray's own leak filters, which go away the moment xray.exe
 * stops, these stay while X1 runs: across a reconnect, a config switch, an
 * unexpected Xray exit, sleep and network changes. They live in a dynamic WFP
 * session owned by the helper, so if X1 itself dies (its stdin closes) Windows
 * removes them and the network is never left locked.
 */
object KillSwitch {
    private var proc: Process? = null
    private var input: Writer? = null
    private val lines = LinkedBlockingQueue<String>()
    @Volatile var active = false; private set
    @Volatile var lastError = ""; private set
    /** what is in place now (for the report) */
    @Volatile var lastCommand = ""; private set

    /** The helper's command for these rules (pure: unit-tested). */
    fun command(exe: String, serverIps: List<String>, strict: Boolean, lan: Boolean): String {
        require(!exe.contains('|')) { "bad path" }
        val ips = serverIps.filter { it.matches(Regex("""[0-9a-fA-F:.]+""")) }.distinct()
        return listOf(
            "SET",
            "exe=$exe",
            "tun4=" + XrayConfig.TUN_NET4,
            "tun6=" + XrayConfig.TUN_NET6,
            "ip=" + ips.joinToString(","),
            // strict needs a known server address, else xray.exe could reach nothing
            "strict=" + if (strict && ips.isNotEmpty()) "1" else "0",
            "lan=" + if (lan) "1" else "0",
        ).joinToString("|")
    }

    /**
     * Puts the filters in place (or replaces them in one transaction, with no
     * gap). Returns null when they are in place, else why not. Blocking (the
     * first call compiles the helper: a few seconds).
     */
    @Synchronized fun engage(exe: String, serverIps: List<String>, strict: Boolean, lan: Boolean): String? {
        if (!Paths.isWindows) return "فقط روی ویندوز"
        val cmd = try { command(exe, serverIps, strict, lan) } catch (e: Exception) { return e.message }
        val err = send(cmd)
        if (err == null) { active = true; lastCommand = cmd; lastError = ""; Timeline.add("کیل‌سوییچ: ${if (cmd.contains("strict=1")) "فقط سرور" else "xray.exe"} · ${serverIps.joinToString(",")}") }
        else { lastError = err; Timeline.add("کیل‌سوییچ نشد: $err") }
        return err
    }

    /** Removes the filters and ends the helper. */
    @Synchronized fun release() {
        val p = proc ?: run { active = false; return }
        try { input?.write("QUIT\n"); input?.flush() } catch (_: Exception) {}
        try { input?.close() } catch (_: Exception) {}
        if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly()
        proc = null; input = null
        if (active) Timeline.add("کیل‌سوییچ برداشته شد")
        active = false; lastCommand = ""
    }

    private fun send(cmd: String): String? {
        if (proc?.isAlive != true && !startHelper()) return lastError.ifEmpty { "کیل‌سوییچ اجرا نشد" }
        return try {
            lines.clear()
            input!!.write(cmd + "\n"); input!!.flush()
            val r = lines.poll(20, TimeUnit.SECONDS) ?: return "کیل‌سوییچ جواب نداد"
            if (r.startsWith("OK")) null else r.removePrefix("ERR").trim()
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }
    }

    private fun startHelper(): Boolean {
        try {
            // in %ProgramData%\X1 (admins only): an elevated X1 runs this script
            val dir = File(Paths.state, "guard").apply { mkdirs() }
            val cs = File(dir, "guard.cs"); val ps = File(dir, "guard.ps1")
            cs.writeBytes(res("x1/guard.cs")); ps.writeBytes(res("x1/guard.ps1"))
            val p = ProcessBuilder(
                "powershell.exe", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass",
                "-File", ps.absolutePath, "-Source", cs.absolutePath,
            ).redirectErrorStream(true).start()
            lines.clear()
            Thread({
                try { p.inputStream.bufferedReader(Charsets.UTF_8).forEachLine { l -> if (l.isNotBlank()) lines.put(l.trim()) } } catch (_: Exception) {}
            }, "x1-guard").apply { isDaemon = true; start() }
            val first = lines.poll(45, TimeUnit.SECONDS)
            if (first != "READY") {
                lastError = first?.removePrefix("ERR")?.trim() ?: "کیل‌سوییچ آماده نشد"
                p.destroyForcibly()
                return false
            }
            proc = p
            input = p.outputStream.bufferedWriter(Charsets.UTF_8)
            return true
        } catch (e: Exception) {
            lastError = e.message ?: e.javaClass.simpleName
            return false
        }
    }

    private fun res(name: String): ByteArray =
        KillSwitch::class.java.classLoader.getResourceAsStream(name)?.use { it.readBytes() } ?: error("$name missing")
}
