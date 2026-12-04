package app.xo.win

import app.xo.xray.XrayConfig
import java.io.File
import java.io.Writer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * X1's kill switch: WFP filters (resources x1/guard.cs, run by guard.ps1 in a
 * PowerShell child process) that let traffic out only through the VPN
 * adapter's own addresses, xray.exe (to anywhere, through any adapter),
 * loopback, DHCP and (optionally) the local network; every other IPv4/IPv6
 * connection is blocked on every adapter, DNS included. Nothing depends on
 * which adapter is the way out, so it works the same over Wi-Fi, Ethernet,
 * USB tethering or another program's TUN (0.1.2).
 *
 * Unlike Xray's own leak filters, which go away the moment xray.exe stops,
 * these stay: across a reconnect, a config switch, an unexpected Xray exit,
 * sleep and network changes, and (0.1.2) also when X1 itself crashes or is
 * killed. They are static WFP objects, not persistent ones, so a Windows
 * restart always removes them: the computer can never stay locked for good.
 * They go when the user turns the VPN off (or "خاموش کردن همه و خروج"); on
 * start X1 finds ones a crash left ([leftover]) and shows the "blocked" state
 * with reconnect / open-the-internet. `X1 --unblock` removes them without a window.
 */
object KillSwitch {
    private var proc: Process? = null
    private var input: Writer? = null
    private val lines = LinkedBlockingQueue<String>()
    @Volatile var active = false; private set
    @Volatile var lastError = ""; private set
    /** what is in place now (for the report) */
    @Volatile var lastCommand = ""; private set

    /** Written while filters are (or may be) in place: the next X1 start checks for leftovers. */
    private val marker get() = File(Paths.state, "killswitch.on")

    /** The helper's command for these rules (pure: unit-tested). */
    fun command(exe: String, lan: Boolean): String {
        require(!exe.contains('|') && !exe.contains('\n')) { "bad path" }
        return listOf(
            "SET",
            "exe=$exe",
            "tun4=" + XrayConfig.TUN_NET4,
            "tun6=" + XrayConfig.TUN_NET6,
            "lan=" + if (lan) "1" else "0",
        ).joinToString("|")
    }

    /**
     * Puts the filters in place (or replaces them in one transaction, with no
     * gap). Returns null when they are in place, else why not. Blocking (the
     * first call compiles the helper: a few seconds).
     */
    @Synchronized fun engage(exe: String, lan: Boolean): String? {
        if (!Paths.isWindows) return "فقط روی ویندوز"
        val cmd = try { command(exe, lan) } catch (e: Exception) { return e.message }
        try { marker.writeText(System.currentTimeMillis().toString()) } catch (_: Exception) {}
        val err = send(cmd)
        if (err == null) { active = true; lastCommand = cmd; lastError = ""; Timeline.add("کیل‌سوییچ: xray.exe، آداپتور X1، loopback${if (lan) "، شبکه‌ی داخلی" else ""}؛ بقیه بسته") }
        else { lastError = err; Timeline.add("کیل‌سوییچ نشد: $err") }
        return err
    }

    /** Removes the filters (also ones a crashed X1 left) and ends the helper. Blocking. */
    @Synchronized fun release(force: Boolean = false) {
        val had = force || active || marker.exists()
        if (proc?.isAlive != true && !had) { active = false; return }
        var ok = true
        if (had) {
            val err = send("OFF")
            if (err != null) { ok = false; lastError = err; Timeline.add("برداشتن کیل‌سوییچ نشد: $err (با راه‌اندازی دوباره‌ی ویندوز حتماً برداشته می‌شود)") }
        }
        quit()
        if (ok) try { marker.delete() } catch (_: Exception) {}
        if (active && ok) Timeline.add("کیل‌سوییچ برداشته شد")
        active = !ok && active
        if (ok) lastCommand = ""
    }

    /**
     * At start: filters a crash (of X1 or the helper) left in place. True
     * when they still block (the helper keeps them; [active] is true), false
     * when there are none. Cheap when the last run ended cleanly (no marker).
     */
    @Synchronized fun leftover(): Boolean {
        if (!Paths.isWindows || !marker.exists()) return false
        val r = sendRaw("STATE")
        val n = r?.removePrefix("OK")?.trim()?.toIntOrNull() ?: 0
        if (n > 0) { active = true; lastCommand = "(left by an earlier run: $n filters)"; Timeline.add("کیل‌سوییچ از اجرای قبلی مانده بود ($n فیلتر)؛ اینترنت بسته است"); return true }
        // none (a Windows restart removed them): nothing to do
        quit()
        try { marker.delete() } catch (_: Exception) {}
        return false
    }

    private fun quit() {
        val p = proc ?: return
        try { input?.write("QUIT\n"); input?.flush() } catch (_: Exception) {}
        try { input?.close() } catch (_: Exception) {}
        if (!p.waitFor(3, TimeUnit.SECONDS)) p.destroyForcibly()
        proc = null; input = null
    }

    /** The helper's answer line ("OK n" / "ERR ..."), or null when it could not be asked. */
    private fun sendRaw(cmd: String): String? {
        if (proc?.isAlive != true && !startHelper()) return null
        return try {
            lines.clear()
            input!!.write(cmd + "\n"); input!!.flush()
            lines.poll(20, TimeUnit.SECONDS)
        } catch (_: Exception) { null }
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
