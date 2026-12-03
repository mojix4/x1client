package app.xo.win

import app.xo.xray.XrayConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.ArrayDeque
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class XrayStatus(
    val on: Boolean = false,
    val starting: Boolean = false,
    val cfgId: String = "",
    val cfgName: String = "",
    val server: String = "",
    val socksPort: Int = 0,
    val iranDirect: Boolean = true,
    val note: String = "",
    /** X1's kill switch filters are in place */
    val killSwitch: Boolean = false,
    /** the VPN is down but the kill switch keeps the internet closed (until reconnect or turning it off) */
    val blocked: Boolean = false,
)

/** What a VPN start is asked for. */
data class VpnRequest(
    val cfgId: String,
    val name: String,
    val server: String,
    /** the proxy outbound JSON, as XrayConfig.outbound made it (server name not yet pinned) */
    val outbound: String,
    val iranDirect: Boolean,
    val killSwitch: Boolean = true,
    val blockQuic: Boolean = true,
    val allowLan: Boolean = true,
)

/**
 * The VPN tab on Windows: xray.exe (Xray-core's Windows release) with its own
 * TUN inbound on Wintun. Xray adds the system routes for 0.0.0.0/0 and ::/0
 * to its adapter, binds its own sockets to the real interface so they do not
 * loop back, and adds WFP filters against leaks (all of it undone by Xray
 * when it stops). X1 starts and stops the process; a stop asks Xray to quit
 * with Ctrl+C first, so it gets to clean up.
 *
 * Since 0.1.1:
 *  - switching config while connected swaps the proxy outbound in place
 *    through Xray's API (`xray api rmo/ado`): TUN, routes and filters stay, so
 *    nothing leaves outside the VPN during the switch;
 *  - [KillSwitch] (setting, on by default) holds WFP filters of X1's own across
 *    restarts, an unexpected Xray exit, sleep and network changes;
 *  - the server name is resolved once and pinned (see XrayConfig.pin);
 *  - a watchdog notices Xray exiting or the server going silent and reconnects
 *    once; [Timeline] records it all for the diagnostics report.
 */
object XrayWin {
    private const val NO_GEO = "فایل‌های geo پیدا نشد؛ فقط دامنه‌های .ir و شبکه‌ی داخلی مستقیم می‌روند"
    private const val NO_WFP = "فیلتر نشت DNS ویندوز (WFP) اضافه نشد؛ VPN بدون آن روشن است"
    const val BLOCKED = "VPN قطع است و کیل‌سوییچ اینترنت را بسته نگه داشته (بدون نشت آی‌پی). دوباره وصل شوید یا VPN را خاموش کنید."

    val status = MutableStateFlow(XrayStatus())
    @Volatile private var proc: Process? = null
    @Volatile private var stopping = false
    private val tail = ArrayDeque<String>()

    /** One start/switch/stop at a time; a newer request makes an older one give up ([gen]). */
    private val opLock = Any()
    @Volatile private var gen = 0
    private val ops = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var health: CoroutineScope? = null

    /** What is running now. */
    private class Session(val req: VpnRequest, val pinned: JSONObject, val ips: List<String>, val socksPort: Int, val apiPort: Int, val geo: Boolean, val wfp: Boolean)
    @Volatile private var session: Session? = null
    /** last automatic reconnect (one per incident: not again within a few minutes) */
    @Volatile private var lastAuto = 0L
    /** server name -> the IPv4 addresses it had: a reconnect behind the kill switch cannot look names up */
    private val resolved = ConcurrentHashMap<String, List<String>>()

    val exe: File get() = Paths.binFile("xray.exe")
    fun available() = exe.exists()
    private val pidFile get() = File(Paths.state, "xray.pid")
    val runConfig: File get() = File(Paths.data, "xray-run.json")

    fun geoReady() = XrayConfig.GEO_FILES.all { Paths.binFile(it).length() > 0 }

    /** "Xray 26.11.9", or "" when xray.exe is missing. */
    fun version(): String {
        if (!available()) return ""
        val r = Shell.run(listOf(exe.absolutePath, "version"), 10_000, Paths.bin)
        return r.out.lineSequence().firstOrNull { it.startsWith("Xray") }?.split(' ')?.take(2)?.joinToString(" ") ?: ""
    }

    enum class Mode { FRESH, IN_PLACE, RESTART }

    /**
     * How a start reaches [next] from what runs now (pure: unit-tested).
     * Another config with the same routing settings: the outbound is swapped
     * in place through the API. A routing change (Iranian sites, QUIC, kill
     * switch): Xray restarts, with the kill switch holding. Nothing running: fresh.
     */
    fun mode(running: Boolean, apiPort: Int, cur: VpnRequest?, next: VpnRequest): Mode = when {
        !running || cur == null -> Mode.FRESH
        apiPort > 0 && cur.iranDirect == next.iranDirect && cur.blockQuic == next.blockQuic &&
            cur.killSwitch == next.killSwitch && cur.allowLan == next.allowLan -> Mode.IN_PLACE
        else -> Mode.RESTART
    }

    /** Starts the VPN, or switches the running one to [req]. Returns at once. */
    fun start(req: VpnRequest) {
        val my = synchronized(this) { ++gen }
        val s = session
        val running = status.value.on && proc?.isAlive == true && s != null
        val m = mode(running, s?.apiPort ?: 0, s?.req, req)
        status.update {
            if (m == Mode.FRESH) XrayStatus(starting = true, cfgId = req.cfgId, cfgName = req.name, server = req.server, iranDirect = req.iranDirect, killSwitch = KillSwitch.active)
            else it.copy(starting = true, note = "")
        }
        ops.launch {
            synchronized(opLock) {
                if (my != gen) return@synchronized
                try {
                    if (m == Mode.IN_PLACE) {
                        val err = switchInPlace(req, my)
                        if (err == null) return@synchronized
                        Timeline.add("جابه‌جایی درجا نشد ($err)؛ Xray با کیل‌سوییچ از نو روشن می‌شود")
                    }
                    fullStart(req, my, wasOn = m != Mode.FRESH)
                } catch (e: Throwable) {
                    Timeline.add("خطا: ${e.message}")
                    failed(req, "وصل نشد: ${e.message ?: e.javaClass.simpleName}", keepBlocked = m != Mode.FRESH)
                }
            }
        }
    }

    /** Server name -> IPv4 addresses (cached for reconnects behind the kill switch). Empty when it cannot be resolved. */
    private fun resolve(host: String): List<String> {
        if (host.isEmpty()) return emptyList()
        if (XrayConfig.isIpLiteral(host)) return listOf(host.trim('[', ']'))
        val fresh = try { InetAddress.getAllByName(host).filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }.distinct() } catch (_: Exception) { emptyList() }
        if (fresh.isNotEmpty()) { resolved[host] = fresh; return fresh }
        return resolved[host].orEmpty()
    }

    private fun pinned(req: VpnRequest): Pair<JSONObject, List<String>> {
        val out = JSONObject(req.outbound)
        val host = XrayConfig.serverAddress(out)
        val ips = resolve(host)
        if (ips.isEmpty()) { Timeline.add("آدرس سرور $host پیدا نشد؛ Xray خودش پیدا می‌کند"); return out to emptyList() }
        return XrayConfig.pin(out, ips.first()) to ips
    }

    private fun guard(req: VpnRequest, ips: List<String>): String? {
        if (!req.killSwitch || !Paths.isWindows) { KillSwitch.release(); return null }
        // Iranian sites go direct from xray.exe, so it may reach any address; otherwise only the server
        return KillSwitch.engage(exe.absolutePath, ips, strict = !req.iranDirect, lan = req.allowLan)
    }

    private fun fullStart(req: VpnRequest, my: Int, wasOn: Boolean) {
        if (!available()) throw Exception("xray.exe کنار برنامه نیست")
        if (!Elevation.isAdmin && Paths.isWindows) throw Exception("برای VPN باید X1 با دسترسی Administrator اجرا شود")
        // an NRPT rule / adapter DNS left by the DNS tab would send Windows' queries outside the TUN
        try { if (DnsMode.guard.hasBackup() && !DnsMode.status.value.on) DnsMode.recover() } catch (_: Exception) {}
        Timeline.add((if (wasOn) "اتصال دوباره: " else "وصل: ") + req.name + " · " + req.server)
        val (out, ips) = pinned(req)
        var note = ""
        guard(req, ips)?.let { note = "کیل‌سوییچ روشن نشد ($it)؛ فیلترهای خود Xray فقط تا وقتی روشن است جلوی نشت را می‌گیرند" }
        killProc()
        var geo = geoReady()
        var wfp = true
        fun opts(port: Int, api: Int) = XrayConfig.Options(iranDirect = req.iranDirect, socksPort = port, geo = geo, wfp = wfp,
            killSwitch = req.killSwitch, blockQuic = req.blockQuic, apiPort = api)
        var port = freePort(); var api = freePort()
        var err = launch(XrayConfig.full(out, opts(port, api)), port, my)
        if (err != null && wfp && XrayConfig.isWfpError(err)) {
            wfp = false; note = NO_WFP; port = freePort(); api = freePort()
            err = launch(XrayConfig.full(out, opts(port, api)), port, my)
        }
        if (err != null && geo && XrayConfig.isGeoError(err)) {
            geo = false; port = freePort(); api = freePort()
            err = launch(XrayConfig.full(out, opts(port, api)), port, my)
        }
        if (my != gen) { killProc(); return }
        if (err != null) throw Exception(err)
        if (!geo && req.iranDirect) note = NO_GEO
        session = Session(req, out, ips, port, api, geo, wfp)
        status.value = XrayStatus(on = true, cfgId = req.cfgId, cfgName = req.name, server = req.server, socksPort = port,
            iranDirect = req.iranDirect, note = note, killSwitch = KillSwitch.active)
        Timeline.add("روشن شد (socks $port، api $api، کیل‌سوییچ ${if (KillSwitch.active) "روشن" else "خاموش"})")
        Crash.mark("VPN on: ${req.name}")
        watch()
        startHealth()
    }

    /** Swaps the proxy outbound of the running Xray; null on success. TUN, routes and filters stay up the whole time. */
    private fun switchInPlace(req: VpnRequest, my: Int): String? {
        val s = session ?: return "no session"
        Timeline.add("جابه‌جایی درجا: ${s.req.name} ← ${req.name}")
        // resolved through the VPN that is still on
        val (out, ips) = pinned(req)
        if (KillSwitch.active) guard(req, (s.ips + ips).distinct())?.let { return "kill switch: $it" }
        val newFile = File(Paths.data, "xray-out-new.json").apply { writeText(XrayConfig.outboundFile(out)) }
        val oldFile = File(Paths.data, "xray-out-old.json").apply { writeText(XrayConfig.outboundFile(s.pinned)) }
        try {
            val server = "--server=127.0.0.1:${s.apiPort}"
            val rm = Shell.run(listOf(exe.absolutePath, "api", "rmo", server, XrayConfig.PROXY), 10_000, Paths.bin)
            if (!rm.ok) return "rmo: ${rm.out.trim().takeLast(200)}"
            val add = Shell.run(listOf(exe.absolutePath, "api", "ado", server, newFile.absolutePath), 10_000, Paths.bin)
            if (!add.ok) {
                val back = Shell.run(listOf(exe.absolutePath, "api", "ado", server, oldFile.absolutePath), 10_000, Paths.bin)
                Timeline.add("ado نشد؛ کانفیگ قبلی ${if (back.ok) "برگشت" else "هم برنگشت"}")
                return "ado: ${add.out.trim().takeLast(200)}"
            }
        } finally {
            newFile.delete(); oldFile.delete()
        }
        if (my != gen) return null
        // keep runConfig in step, for the report and the next restart
        try { runConfig.writeText(XrayConfig.full(out, XrayConfig.Options(iranDirect = req.iranDirect, socksPort = s.socksPort, geo = s.geo, wfp = s.wfp, killSwitch = req.killSwitch, blockQuic = req.blockQuic, apiPort = s.apiPort))) } catch (_: Exception) {}
        session = Session(req, out, ips, s.socksPort, s.apiPort, s.geo, s.wfp)
        if (KillSwitch.active) guard(req, ips)
        val ms = httpDelay(s.socksPort).takeIf { it > 0 } ?: httpDelay(s.socksPort)
        Timeline.add("جابه‌جا شد به ${req.name} · ${if (ms > 0) "${ms}ms" else "سرور تازه جواب نداد"}")
        status.update {
            it.copy(on = true, starting = false, cfgId = req.cfgId, cfgName = req.name, server = req.server, iranDirect = req.iranDirect,
                killSwitch = KillSwitch.active, blocked = false,
                note = if (ms > 0) "" else "به «${req.name}» رفت ولی این سرور جواب نمی‌دهد")
        }
        Crash.mark("VPN switch: ${req.name}")
        return null
    }

    private fun failed(req: VpnRequest, why: String, keepBlocked: Boolean) {
        stopHealth()
        killProc()
        session = null
        val hold = keepBlocked && KillSwitch.active
        if (!hold) KillSwitch.release()
        status.value = XrayStatus(note = if (hold) "$why\n$BLOCKED" else why, iranDirect = req.iranDirect, killSwitch = hold, blocked = hold)
    }

    /** Starts xray.exe with [config]; null once its SOCKS port answers, else the reason it did not start. */
    private fun launch(config: String, port: Int, my: Int): String? {
        killProc()
        runConfig.writeText(config)
        synchronized(tail) { tail.clear() }
        val pb = ProcessBuilder(exe.absolutePath, "run", "-c", runConfig.absolutePath).directory(Paths.bin).redirectErrorStream(true)
        pb.environment()["XRAY_LOCATION_ASSET"] = Paths.bin.absolutePath
        val p = pb.start()
        proc = p
        try { pidFile.writeText("${p.pid()}\n${exe.absolutePath}") } catch (_: Exception) {}
        Thread({
            try {
                p.inputStream.bufferedReader().forEachLine { l ->
                    synchronized(tail) { tail.addLast(l); while (tail.size > 300) tail.removeFirst() }
                }
            } catch (_: Exception) {}
        }, "xray-log").apply { isDaemon = true; start() }
        // the TUN can take a few seconds (Xray retries the adapter setup for up to 15 s)
        val until = System.currentTimeMillis() + 25_000
        while (System.currentTimeMillis() < until) {
            if (my != gen) return "cancelled"
            if (!p.isAlive) return lastError() ?: "Xray بسته شد (کد ${p.exitValue()})"
            if (portOpen(port)) {
                Thread.sleep(300)
                return if (p.isAlive) null else lastError() ?: "Xray بسته شد"
            }
            Thread.sleep(200)
        }
        return "Xray در ۲۵ ثانیه آماده نشد" + (lastError()?.let { ": $it" } ?: "")
    }

    /** The most telling lines of Xray's output (errors first). */
    fun lastError(): String? {
        val lines = synchronized(tail) { tail.toList() }
        // Xray's deprecation notices are "[Warning] common/errors: ..."; they are not why it stopped
        val bad = lines.filter { l -> !l.contains("[Warning]") && listOf("[Error]", "failed", "Failed", "panic", "invalid", "not found", "denied").any { l.contains(it) } }
        return (bad.ifEmpty { lines }).takeLast(3).joinToString("\n").trim().ifEmpty { null }
    }

    fun log(): String = synchronized(tail) { tail.joinToString("\n") }

    /** Xray exiting on its own: shown at once, then one automatic reconnect (behind the kill switch). */
    private fun watch() {
        val p = proc ?: return
        Thread({
            p.waitFor()
            if (stopping || proc !== p) return@Thread
            val why = lastError() ?: "کد ${p.exitValue()}"
            proc = null
            try { pidFile.delete() } catch (_: Exception) {}
            Timeline.add("Xray خودش بسته شد (کد ${p.exitValue()}): $why")
            autoReconnect("Xray بسته شد: $why")
        }, "xray-watch").apply { isDaemon = true; start() }
    }

    /** One reconnect per incident; a second failure within a few minutes leaves it off (kill switch still holding). */
    private fun autoReconnect(why: String) {
        val s = session ?: return
        stopHealth()
        val now = System.currentTimeMillis()
        if (now - lastAuto < 3 * 60_000) {
            Timeline.add("اتصال دوباره‌ی خودکار همین تازگی امتحان شده بود؛ خاموش ماند")
            failed(s.req, why, keepBlocked = true)
            return
        }
        lastAuto = now
        status.update { it.copy(on = false, starting = true, note = "$why\nدوباره وصل می‌شود…", killSwitch = KillSwitch.active) }
        val my = synchronized(this) { ++gen }
        ops.launch {
            synchronized(opLock) {
                if (my != gen) return@synchronized
                try { fullStart(s.req, my, wasOn = true) } catch (e: Throwable) {
                    Timeline.add("اتصال دوباره نشد: ${e.message}")
                    failed(s.req, "$why\nاتصال دوباره هم نشد: ${e.message ?: ""}", keepBlocked = true)
                }
            }
        }
    }

    /**
     * Every 15 s: the server answers through Xray's SOCKS port? Four misses in
     * a row (a minute) while xray.exe still runs: one reconnect. Also notes
     * sleep/resume (a jump in the clock) and network changes in the timeline.
     */
    private fun startHealth() {
        stopHealth()
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        health = sc
        sc.launch {
            var misses = 0
            var net = NetWatch.signature()
            var last = System.currentTimeMillis()
            while (isActive) {
                delay(15_000)
                val now = System.currentTimeMillis()
                if (now - last > 60_000) Timeline.add("ویندوز از خواب برگشت (${(now - last) / 1000} ثانیه وقفه)")
                last = now
                val n = NetWatch.signature()
                if (n != net && n.isNotEmpty()) { Timeline.add("شبکه عوض شد: $n"); net = n }
                val s = session ?: break
                if (proc?.isAlive != true || status.value.starting) continue
                val ms = httpDelay(s.socksPort)
                if (ms > 0) {
                    if (misses >= 2) Timeline.add("سرور دوباره جواب داد (${ms}ms)")
                    if (misses > 0 && status.value.note.startsWith("سرور")) status.update { it.copy(note = "") }
                    misses = 0; continue
                }
                misses++
                if (misses == 2) { Timeline.add("سرور ۳۰ ثانیه جواب نداده"); status.update { it.copy(note = "سرور جواب نمی‌دهد…") } }
                if (misses >= 4) {
                    Timeline.add("سرور یک دقیقه جواب نداد")
                    misses = 0
                    if (System.currentTimeMillis() - lastAuto > 3 * 60_000) {
                        killProcQuiet()
                        autoReconnect("سرور یک دقیقه جواب نداد")
                        break
                    }
                }
            }
        }
    }

    private fun stopHealth() { health?.cancel(); health = null }

    /** Turns the VPN off (and the kill switch with it). Blocking (Xray gets a few seconds to remove its routes): call off the UI thread. */
    fun stop() {
        synchronized(this) { ++gen }
        val was = status.value
        stopHealth()
        synchronized(opLock) {
            killProc()
            session = null
            KillSwitch.release()
        }
        if (was.on || was.blocked) Timeline.add("خاموش شد")
        status.value = XrayStatus(note = if (was.on || was.blocked) "" else was.note, iranDirect = was.iranDirect)
    }

    private fun killProcQuiet() { stopping = true; try { killProc() } finally { stopping = false } }

    private fun killProc() {
        val p = proc ?: return
        stopping = true
        try { gracefulStop(p.pid(), p) } finally {
            proc = null; stopping = false
            try { pidFile.delete() } catch (_: Exception) {}
        }
    }

    /** Ctrl+C first (Xray then removes its routes, WFP filters and adapter), then a hard kill. */
    private fun gracefulStop(pid: Long, p: Process?) {
        val alive = { p?.isAlive ?: ProcessHandle.of(pid).map { it.isAlive }.orElse(false) }
        if (Paths.isWindows && alive()) Shell.ps(ctrlC(pid), 15_000)
        val deadline = System.currentTimeMillis() + 5000
        while (alive() && System.currentTimeMillis() < deadline) Thread.sleep(100)
        if (alive()) {
            if (p != null) p.destroyForcibly().waitFor(3, TimeUnit.SECONDS)
            else ProcessHandle.of(pid).ifPresent { it.destroyForcibly() }
        }
    }

    /** PowerShell that sends Ctrl+C to the console of process [pid] (Java starts it with a hidden console). */
    fun ctrlC(pid: Long) = """
        Add-Type -Namespace X1 -Name K -MemberDefinition @'
        [DllImport("kernel32.dll")] public static extern bool FreeConsole();
        [DllImport("kernel32.dll")] public static extern bool AttachConsole(uint p);
        [DllImport("kernel32.dll")] public static extern bool SetConsoleCtrlHandler(System.IntPtr h, bool add);
        [DllImport("kernel32.dll")] public static extern bool GenerateConsoleCtrlEvent(uint e, uint g);
        '@
        [X1.K]::FreeConsole() | Out-Null
        if ([X1.K]::AttachConsole($pid)) {
          [X1.K]::SetConsoleCtrlHandler([System.IntPtr]::Zero, ${'$'}true) | Out-Null
          [X1.K]::GenerateConsoleCtrlEvent(0, 0) | Out-Null
          Start-Sleep -Milliseconds 500
          [X1.K]::FreeConsole() | Out-Null
          exit 0
        }
        exit 1
    """.trimIndent()

    /** At start-up: an xray.exe of ours left running by a crash (the VPN would stay on with no window) is stopped. */
    fun cleanupStale() {
        val f = pidFile
        if (!f.exists()) return
        try {
            val lines = f.readLines()
            val pid = lines.firstOrNull()?.trim()?.toLongOrNull()
            val path = lines.getOrNull(1)?.trim().orEmpty()
            if (pid != null) ProcessHandle.of(pid).ifPresent { h ->
                val cmd = h.info().command().orElse("")
                if (h.isAlive && cmd.isNotEmpty() && (cmd.equals(path, true) || File(cmd).name.equals("xray.exe", true))) gracefulStop(pid, null)
            }
        } catch (_: Exception) {}
        f.delete()
    }

    // ---------------------------------------------------------------- delay

    /** Live ping while connected: generate_204 through Xray's SOCKS port (ms), or -1. */
    fun measure(): Int {
        val s = status.value
        if (!s.on || s.socksPort <= 0) return -1
        return httpDelay(s.socksPort)
    }

    /**
     * v2rayN-style real delay of one outbound: a throwaway xray.exe with only
     * a SOCKS inbound and this outbound, then generate_204 through it (twice
     * on one kept-alive connection; the warm one counts). -1 when it fails,
     * Int.MIN_VALUE when xray.exe is not here. Blocking.
     */
    fun realDelay(outbound: JSONObject): Int {
        if (!available()) return Int.MIN_VALUE
        val port = freePort()
        val cfg = File.createTempFile("x1-delay-", ".json", Paths.data)
        var p: Process? = null
        return try {
            cfg.writeText(XrayConfig.forDelay(outbound, port))
            val pb = ProcessBuilder(exe.absolutePath, "run", "-c", cfg.absolutePath).directory(Paths.bin).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            pb.environment()["XRAY_LOCATION_ASSET"] = Paths.bin.absolutePath
            p = pb.start()
            val until = System.currentTimeMillis() + 6000
            while (System.currentTimeMillis() < until && p.isAlive && !portOpen(port)) Thread.sleep(50)
            if (!p.isAlive || !portOpen(port)) -1 else httpDelay(port)
        } catch (_: Exception) {
            -1
        } finally {
            p?.destroyForcibly()
            p?.waitFor(2, TimeUnit.SECONDS)
            cfg.delete()
        }
    }

    /**
     * Two GETs of generate_204 through the SOCKS port at 127.0.0.1:[port], on
     * one kept-alive TLS connection, like libv2ray's measureDelay: the second
     * (warm) one is the number, or -1. The name goes to Xray as a domain
     * (SOCKS5 ATYP 3), so a poisoned local DNS cannot spoil the test.
     */
    fun httpDelay(port: Int, host: String = "www.gstatic.com", path: String = "/generate_204"): Int = try {
        Socket().use { raw ->
            raw.soTimeout = 7000
            raw.connect(InetSocketAddress("127.0.0.1", port), 2000)
            Socks5.connect(raw, host, 443)
            val tls = (javax.net.ssl.SSLSocketFactory.getDefault() as javax.net.ssl.SSLSocketFactory).createSocket(raw, host, 443, true) as javax.net.ssl.SSLSocket
            tls.use { t ->
                t.soTimeout = 7000
                val req = "GET $path HTTP/1.1\r\nHost: $host\r\nUser-Agent: X1\r\nConnection: keep-alive\r\n\r\n".toByteArray()
                var last = -1
                for (i in 0 until 2) {
                    val t0 = System.nanoTime()
                    if (i == 0) t.startHandshake()
                    t.outputStream.write(req); t.outputStream.flush()
                    val code = Socks5.readResponse(t.inputStream)
                    if (code != 204 && code != 200) return@use if (last > 0) last else -1
                    last = ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)
                }
                last
            }
        }
    } catch (_: Exception) {
        -1
    }

    private fun portOpen(port: Int): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", port), 200) }; true
    } catch (_: Exception) { false }

    private fun freePort(): Int = try { ServerSocket(0).use { it.localPort } } catch (_: Exception) { 10808 }
}
