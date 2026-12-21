package app.xo.win

import app.xo.xray.GeoIp
import app.xo.xray.LearnedIr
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
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.ArrayDeque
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
    /** 0.1.2: the interface Xray's own connections go out of ("" = Xray's auto) */
    val outIface: String = "",
)

/** What a VPN start is asked for. */
data class VpnRequest(
    val cfgId: String,
    val name: String,
    val server: String,
    /** the proxy outbound JSON, as XrayConfig.outbound made it (the server name stays a name: Xray resolves it) */
    val outbound: String,
    val iranDirect: Boolean,
    val killSwitch: Boolean = true,
    val blockQuic: Boolean = true,
    val allowLan: Boolean = true,
    /** every VPN config's server host: Xray's DNS resolves them direct, so a later in-place switch to them works */
    val serverNames: List<String> = emptyList(),
    /** «همیشه از VPN» / «همیشه مستقیم», as typed */
    val alwaysVpn: String = "",
    val alwaysDirect: String = "",
    /** learning Iranian sites is on (the DNS log is read) */
    val learnIr: Boolean = false,
    /** the learned Iranian sites to give the Iranian resolver (LearnedIr.forConfig) */
    val learned: List<String> = emptyList(),
    /** 0.2.8: split tunnel by program */
    val split: app.xo.data.Split = app.xo.data.Split(),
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
 *  - a watchdog notices Xray exiting or the server going silent and reconnects
 *    once; [Timeline] records it all for the diagnostics report.
 *
 * Since 0.1.2:
 *  - the server name is NOT resolved by X1 (a fake-IP resolver of another TUN
 *    would answer 198.18.x and it goes stale): Xray resolves it itself,
 *    direct, through the outbound network (XrayConfig.full);
 *  - Xray's sockets are bound to the interface [NetRoutes] picks from the
 *    routing table (split /1 routes included); the watchdog re-checks it and
 *    restarts Xray behind the kill switch when the way out changes;
 *  - X1's routes include 0.0.0.0/1 + 128.0.0.0/1 (and the IPv6 halves) so
 *    another adapter's split routes cannot take apps past the TUN;
 *  - Iranian sites by IP, DNS split, override lists and learned Iranian sites
 *    as in Android 0.4.3/0.4.4.
 */
object XrayWin {
    private const val NO_GEO = "فایل‌های geo پیدا نشد؛ فقط شبکه‌ی داخلی (و فهرست «همیشه مستقیم») مستقیم می‌رود"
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
    private class Session(
        val req: VpnRequest, val out: JSONObject, val opts: XrayConfig.Options,
        /** why this outbound interface (for the report) */
        val ifaceWhy: String,
        val learnCtx: LearnedIr.Ctx?, val dnsLog: File?,
    ) {
        val socksPort get() = opts.socksPort
        val apiPort get() = opts.apiPort
        val outIface get() = opts.outIface
    }
    @Volatile private var session: Session? = null
    /** last automatic reconnect (one per incident: not again within a few minutes) */
    @Volatile private var lastAuto = 0L
    /** interfaces the server went silent through: the next pick prefers another one */
    @Volatile private var avoid: Set<String> = emptySet()
    /** the last interface choice and why (for the report) */
    @Volatile var lastIfaceWhy = ""; private set

    /** 0.1.2: receives DNS answers from Xray's log (the learning of Iranian sites); set by the UI. */
    @Volatile var learnSink: ((List<LearnedIr.Answer>, LearnedIr.Ctx) -> Unit)? = null
    private val dnsLogFile get() = File(Paths.data, "xray-dns.log")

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
            cur.killSwitch == next.killSwitch && cur.allowLan == next.allowLan &&
            cur.alwaysVpn == next.alwaysVpn && cur.alwaysDirect == next.alwaysDirect && cur.learnIr == next.learnIr && cur.split == next.split &&
            nameCovered(cur, next) -> Mode.IN_PLACE
        else -> Mode.RESTART
    }

    /** The running config's DNS can resolve [next]'s server (an IP, or a name it was given): else a switch must restart Xray. */
    fun nameCovered(cur: VpnRequest, next: VpnRequest): Boolean {
        fun host(r: VpnRequest) = try { XrayConfig.serverAddress(JSONObject(r.outbound)) } catch (_: Exception) { "" }
        val want = XrayConfig.serverDomains(listOf(host(next)))
        if (want.isEmpty()) return true
        val have = XrayConfig.serverDomains(cur.serverNames + host(cur)).toSet()
        return want.all { it in have }
    }

    /** Starts the VPN, or switches the running one to [req]. Returns at once. */
    fun start(req: VpnRequest) {
        val my = synchronized(this) { ++gen }
        val s = session
        val running = status.value.on && proc?.isAlive == true && s != null
        val m = mode(running, s?.apiPort ?: 0, s?.req, req)
        // the internet is held closed now (a drop, or filters a crash left): a failed start keeps it closed
        val held = status.value.blocked || KillSwitch.active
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
                    failed(req, "وصل نشد: ${e.message ?: e.javaClass.simpleName}", keepBlocked = m != Mode.FRESH || held)
                }
            }
        }
    }

    private fun guard(req: VpnRequest): String? {
        if (!req.killSwitch || !Paths.isWindows) { KillSwitch.release(); return null }
        // xray.exe may reach any address through any adapter: the server (resolved by Xray), direct sites, resolvers
        return KillSwitch.engage(exe.absolutePath, lan = req.allowLan)
    }

    /** The interface for Xray's sockets now ("" = let Xray pick: no route table was readable). */
    private fun pickIface(current: String): Pair<NetRoutes.Choice?, NetRoutes.Snapshot?> {
        val snap = try { NetRoutes.snapshot() } catch (_: Exception) { null }
        val c = snap?.let { NetRoutes.choose(it, current = current, avoid = avoid) }
        lastIfaceWhy = c?.why ?: if (snap == null) "route table not readable: Xray's auto" else "no interface routes to the internet: Xray's auto"
        return c to snap
    }

    private fun fullStart(req: VpnRequest, my: Int, wasOn: Boolean) {
        if (!available()) throw Exception("xray.exe کنار برنامه نیست")
        if (!Elevation.isAdmin && Paths.isWindows) throw Exception("برای VPN باید X1 با دسترسی Administrator اجرا شود")
        // an NRPT rule / adapter DNS left by the DNS tab would send Windows' queries outside the TUN
        try { if (DnsMode.guard.hasBackup() && !DnsMode.status.value.on) DnsMode.recover() } catch (_: Exception) {}
        Timeline.add((if (wasOn) "اتصال دوباره: " else "وصل: ") + req.name + " · " + req.server)
        val out = JSONObject(req.outbound)
        var note = ""
        guard(req)?.let { note = "کیل‌سوییچ روشن نشد ($it)؛ فیلترهای خود Xray فقط تا وقتی روشن است جلوی نشت را می‌گیرند" }
        // the way out, from the routing table (X1's TUN left out), before the old Xray goes
        val (choice, _) = pickIface(session?.outIface ?: status.value.outIface)
        Timeline.add("خروجی: " + lastIfaceWhy)
        killProc()
        var geo = geoReady()
        var wfp = true
        val ov = try { XrayConfig.Overrides.of(req.alwaysVpn, req.alwaysDirect) } catch (_: Exception) { XrayConfig.Overrides() }
        val localDns = XrayConfig.localDns(choice?.iface?.dns.orEmpty())
        // learning: Xray's DNS answers go to a log the app reads (only with the Iranian routing and the geo files)
        val irSet = if (req.learnIr && req.iranDirect && geo) GeoIp.load(Paths.binFile("geoip.dat"))?.takeIf { it.size > 0 } else null
        val log = if (irSet != null) dnsLogFile.also { it.delete() } else null
        fun opts(port: Int, api: Int) = XrayConfig.Options(iranDirect = req.iranDirect, socksPort = port, geo = geo, wfp = wfp,
            killSwitch = req.killSwitch, blockQuic = req.blockQuic, apiPort = api, outIface = choice?.alias.orEmpty(),
            overrides = ov, localDns = localDns, learned = if (geo) req.learned else emptyList(),
            accessLog = if (geo) log?.absolutePath else null, serverNames = req.serverNames, split = req.split)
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
        val o = opts(port, api)
        val ctx = if (irSet != null && o.accessLog != null) LearnedIr.Ctx(XrayConfig.REMOTE_DNS.toSet(), localDns.toSet(), irSet, ov) else null
        session = Session(req, out, o, lastIfaceWhy, ctx, if (ctx != null) log else null)
        status.value = XrayStatus(on = true, cfgId = req.cfgId, cfgName = req.name, server = req.server, socksPort = port,
            iranDirect = req.iranDirect, note = note, killSwitch = KillSwitch.active, outIface = o.outIface)
        Timeline.add("روشن شد (socks $port، api $api، خروجی ${o.outIface.ifEmpty { "auto" }}، کیل‌سوییچ ${if (KillSwitch.active) "روشن" else "خاموش"})")
        Crash.mark("VPN on: ${req.name}")
        watch()
        startHealth()
    }

    /** Swaps the proxy outbound of the running Xray; null on success. TUN, routes and filters stay up the whole time. */
    private fun switchInPlace(req: VpnRequest, my: Int): String? {
        val s = session ?: return "no session"
        Timeline.add("جابه‌جایی درجا: ${s.req.name} ← ${req.name}")
        // the server name stays a name: the running Xray's DNS has it among serverNames (mode() checked)
        val out = JSONObject(req.outbound)
        val newFile = File(Paths.data, "xray-out-new.json").apply { writeText(XrayConfig.outboundFile(out)) }
        val oldFile = File(Paths.data, "xray-out-old.json").apply { writeText(XrayConfig.outboundFile(s.out)) }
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
        try { runConfig.writeText(XrayConfig.full(out, s.opts)) } catch (_: Exception) {}
        session = Session(req.copy(serverNames = s.req.serverNames, learned = s.req.learned), out, s.opts, s.ifaceWhy, s.learnCtx, s.dnsLog)
        val ms = httpDelay(s.socksPort).takeIf { it > 0 } ?: httpDelay(s.socksPort)
        Timeline.add("جابه‌جا شد به ${req.name} · ${if (ms > 0) "${ms}ms" else "سرور تازه جواب نداد"}")
        status.update {
            it.copy(on = true, starting = false, cfgId = req.cfgId, cfgName = req.name, server = req.server, iranDirect = req.iranDirect,
                killSwitch = KillSwitch.active, blocked = false, outIface = s.outIface,
                note = if (ms > 0) "" else "به «${req.name}» رفت ولی این سرور جواب نمی‌دهد")
        }
        Crash.mark("VPN switch: ${req.name}")
        return null
    }

    private fun failed(req: VpnRequest, why: String, keepBlocked: Boolean) {
        stopHealth()
        drain()
        killProc()
        session = null
        try { dnsLogFile.delete() } catch (_: Exception) {}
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
    private fun autoReconnect(why: String, counts: Boolean = true) {
        val s = session ?: return
        stopHealth()
        val now = System.currentTimeMillis()
        if (counts && now - lastAuto < 3 * 60_000) {
            Timeline.add("اتصال دوباره‌ی خودکار همین تازگی امتحان شده بود؛ خاموش ماند")
            failed(s.req, why, keepBlocked = true)
            return
        }
        if (counts) lastAuto = now
        drain()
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
     * Every 15 s: network/sleep checks; every 30 s: the server answers through Xray's SOCKS port?
     * Three misses in a row (a minute and a half) while xray.exe still runs: one reconnect. Also notes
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
            var tick = 0
            while (isActive) {
                delay(15_000)
                tick++
                val now = System.currentTimeMillis()
                val woke = now - last > 60_000
                if (woke) Timeline.add("ویندوز از خواب برگشت (${(now - last) / 1000} ثانیه وقفه)")
                last = now
                val n = NetWatch.signature()
                val changed = n != net && n.isNotEmpty()
                if (changed) { Timeline.add("شبکه عوض شد: $n"); net = n }
                val s = session ?: break
                if (tick % 4 == 0) drain()
                if (proc?.isAlive != true || status.value.starting) continue
                // the way out: on a network change, after sleep, and once a minute anyway (another TUN can come and go
                // without the addresses changing)
                if (changed || woke || tick % 4 == 0) {
                    val (c, _) = pickIface(s.outIface)
                    if (c != null && c.alias != s.outIface) {
                        Timeline.add("خروجی عوض شد: ${s.outIface.ifEmpty { "auto" }} ← ${c.why}")
                        killProcQuiet()
                        autoReconnect("راه خروج اینترنت عوض شد (${c.alias})", counts = false)
                        break
                    }
                }
                // the server check every 30 s (every other tick); the network checks above stay at 15 s
                if (tick % 2 != 0) continue
                val ms = httpDelay(s.socksPort)
                if (ms > 0) {
                    if (misses >= 2) Timeline.add("سرور دوباره جواب داد (${ms}ms)")
                    if (misses > 0 && status.value.note.startsWith("سرور")) status.update { it.copy(note = "") }
                    misses = 0; continue
                }
                misses++
                if (misses == 2) { Timeline.add("سرور یک دقیقه جواب نداده"); status.update { it.copy(note = "سرور جواب نمی‌دهد…") } }
                if (misses >= 3) {
                    Timeline.add("سرور یک دقیقه و نیم جواب نداد")
                    misses = 0
                    if (System.currentTimeMillis() - lastAuto > 3 * 60_000) {
                        // the next pick prefers another way out, if there is one
                        if (s.outIface.isNotEmpty()) avoid = setOf(s.outIface)
                        killProcQuiet()
                        autoReconnect("سرور یک دقیقه و نیم جواب نداد")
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
            drain()
            killProc()
            session = null
            avoid = emptySet()
            try { dnsLogFile.delete() } catch (_: Exception) {}
            KillSwitch.release()
        }
        if (was.on || was.blocked) Timeline.add("خاموش شد")
        status.value = XrayStatus(note = if (was.on || was.blocked) "" else was.note, iranDirect = was.iranDirect)
    }

    /**
     * Reads and empties Xray's DNS log (the learning of Iranian sites, as on
     * Android 0.4.4), handing the answers to [learnSink]. Xray appends to the
     * file, so emptying it while Xray runs is safe; if Windows refuses, the
     * part already read is skipped next time.
     */
    @Synchronized private fun drain() {
        val s = session ?: return
        val f = s.dnsLog ?: return
        val ctx = s.learnCtx ?: return
        val text = try {
            if (!f.exists() || f.length() <= logOffset) { if (f.length() < logOffset) logOffset = 0; return }
            java.io.RandomAccessFile(f, "rw").use { r ->
                r.seek(logOffset)
                val n = (r.length() - logOffset).coerceAtMost(4L shl 20).toInt()
                val b = ByteArray(n); r.readFully(b)
                logOffset = try { r.setLength(0); 0L } catch (_: Exception) { logOffset + n }
                String(b)
            }
        } catch (_: Exception) { return }
        val answers = text.lineSequence().filter { it.contains(" -> [") }.mapNotNull { LearnedIr.parse(it) }.distinct().toList()
        if (answers.isNotEmpty()) try { learnSink?.invoke(answers, ctx) } catch (_: Exception) {}
    }
    private var logOffset = 0L

    /**
     * At start: kill switch filters a crashed or killed X1 left in place. The
     * internet stays closed and the VPN tab shows it, with reconnect and
     * turn-off-and-open. Blocking (a few seconds when there are some).
     */
    fun recoverLeftover() {
        if (!KillSwitch.leftover()) return
        status.value = XrayStatus(note = "X1 پیش از این درست بسته نشد.\n$BLOCKED", killSwitch = true, blocked = true)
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

    /** 0.2.1: X1's VPN or WireGuard is up (or the kill switch holds): this PC's own traffic goes into a tunnel. */
    fun tunnelUp(): Boolean {
        val s = status.value
        return s.on || s.starting || s.blocked || WgWin.status.value.upId.isNotEmpty()
    }

    /** 0.2.1: the real adapter to the internet (X1's TUN and the WireGuard adapter, both named X1, left out). */
    fun directIface(): NetRoutes.Choice? {
        if (!tunnelUp()) return foreignDirect()
        val snap = try { NetRoutes.snapshot() } catch (_: Exception) { null } ?: return null
        return NetRoutes.choose(snap, current = session?.outIface ?: status.value.outIface)
    }

    @Volatile private var snapAt = 0L
    @Volatile private var snapLast: NetRoutes.Snapshot? = null

    /** The route table, read at most every 15 s (PowerShell is slow and pings come in bursts). */
    private fun snapCached(): NetRoutes.Snapshot? {
        val now = System.currentTimeMillis()
        if (now - snapAt > 15_000) { snapLast = try { NetRoutes.snapshot() } catch (_: Exception) { null }; snapAt = now }
        return snapLast
    }

    /**
     * 0.2.7: another program's tunnel (v2rayN TUN, another VPN) carries this
     * PC's traffic: the real adapter to bind pings to, so they measure this
     * PC's own way to a server and not that tunnel. Null otherwise.
     */
    fun foreignDirect(): NetRoutes.Choice? {
        if (!Paths.isWindows) return null
        val snap = snapCached() ?: return null
        if (NetRoutes.foreignTunnel(snap) == null) return null
        return NetRoutes.physical(snap)
    }

    /**
     * 0.2.1: how X1's own pings leave this PC. No tunnel: the normal way.
     * WireGuard: bound to the real adapter's address (Windows' strong host
     * model keeps it on that adapter). X1's VPN: through a throwaway Xray
     * bound to the real adapter, because the kill switch lets only xray.exe
     * out past the TUN. [block] gets the proxy (or null) and the source address (or null).
     * [proxy] (0.5.1): the throwaway Xray under WireGuard too, for what cannot
     * bind a source address itself (an HTTP fetch of a sub).
     */
    fun <T> direct(proxy: Boolean = false, block: (java.net.Proxy?, java.net.InetAddress?) -> T): T {
        val c = directIface() ?: return block(null, null)
        val src = c.iface.addrs.firstOrNull { it.matches(Regex("""\d+\.\d+\.\d+\.\d+""")) && !it.startsWith("169.254.") }
            ?.let { try { java.net.InetAddress.getByName(it) } catch (_: Exception) { null } }
        val vpn = status.value.let { it.on || it.starting || it.blocked }
        if ((!vpn && !proxy) || !available()) return block(null, src)
        val port = freePort()
        val cfg = File.createTempFile("x1-direct-", ".json", Paths.data)
        var p: Process? = null
        try {
            cfg.writeText(XrayConfig.forDirect(port, c.alias))
            val pb = ProcessBuilder(exe.absolutePath, "run", "-c", cfg.absolutePath).directory(Paths.bin).redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            pb.environment()["XRAY_LOCATION_ASSET"] = Paths.bin.absolutePath
            p = pb.start()
            val until = System.currentTimeMillis() + 6000
            while (System.currentTimeMillis() < until && p.isAlive && !portOpen(port)) Thread.sleep(50)
            return block(if (p.isAlive && portOpen(port)) java.net.Proxy(java.net.Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port)) else null, src)
        } finally {
            p?.destroyForcibly()
            p?.waitFor(2, TimeUnit.SECONDS)
            cfg.delete()
        }
    }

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
            // 0.2.1: while a tunnel is up, the test goes straight out of the real adapter, not through the tunnel
            cfg.writeText(XrayConfig.forDelay(outbound, port, directIface()?.alias.orEmpty()))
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
