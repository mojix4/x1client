package app.xo.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.xo.data.Cfg
import app.xo.data.Geo
import app.xo.data.Links
import app.xo.data.Pinger
import app.xo.data.Ribbon
import app.xo.data.Store
import app.xo.data.WgTun
import app.xo.dns.Tests
import app.xo.win.Crash
import app.xo.win.DnsMode
import app.xo.win.Elevation
import app.xo.win.Paths
import app.xo.win.Prefs
import app.xo.win.WgWin
import app.xo.win.VpnRequest
import app.xo.win.XrayWin
import app.xo.xray.XrayConfig
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * What the screens need: the Android app's Vm and MainActivity.VmImpl in one
 * class. Same rules: one connection at a time (DNS, VPN or WireGuard), the
 * DNS entry fails over through the ribbon, nothing selected = auto-pick.
 */
class Vm(val store: Store, private val scope: CoroutineScope) {
    var dnsBusy by mutableStateOf(false)
    var vpnBusy by mutableStateOf(false)
    /** 0 DNS, 1 VPN, 2 WireGuard. 0.1.2: X1 opens on the VPN tab. */
    var tab by mutableIntStateOf(1)
    var settingsOpen by mutableStateOf(false)
    /** Settings: Iranian sites skip the VPN (Xray routing). */
    var iranDirect by mutableStateOf(Prefs.app.getBoolean("iran_direct", true))
    /** Settings: kill switch (X1's WFP filters hold while the VPN reconnects, switches or Xray dies). */
    var killSwitch by mutableStateOf(Prefs.app.getBoolean("kill_switch", true))
    /** Settings: QUIC (UDP 443) refused through the VPN so YouTube and browsers use TCP at once. */
    var blockQuic by mutableStateOf(Prefs.app.getBoolean("block_quic", true))
    /** the diagnostics report is being gathered */
    var reportBusy by mutableStateOf(false)
    /** id -> ms; Pinger.FAIL for no answer, TESTING while it runs. */
    val pings = mutableStateMapOf<String, Int>()
    /** id -> tab whose ping is in [pings] (0 DNS, 1 VPN): the two tabs measure different things. */
    val pingTab = HashMap<String, Int>()
    private var snack: SnackbarHostState? = null
    val wg = WgWin

    init {
        // 0.1.2: Iranian sites learned from the tunnel's DNS answers (Android 0.4.4)
        XrayWin.learnSink = { answers, ctx ->
            if (store.state.value.learnIr) {
                val now = System.currentTimeMillis()
                val cur = store.state.value.learnedIr
                if (app.xo.xray.LearnedIr.observe(cur, answers, ctx, now) !== cur) store.editLearned { app.xo.xray.LearnedIr.observe(it, answers, ctx, now) }
            }
        }
    }

    /** false when the user said no to UAC: connecting will not work */
    val admin: Boolean = !Paths.isWindows || Elevation.isAdmin

    /** A failure inside a connect or ping shows its text instead of closing the app. */
    private val onError = CoroutineExceptionHandler { _, e ->
        dnsBusy = false; vpnBusy = false
        toast("خطا: ${e.message ?: e.javaClass.simpleName}")
    }

    fun launch(block: suspend CoroutineScope.() -> Unit) { scope.launch(onError, block = block) }

    /** Runs a UI action; an exception becomes a message instead of a crash. */
    fun safe(block: () -> Unit) {
        try { block() } catch (e: Throwable) {
            dnsBusy = false; vpnBusy = false
            toast("خطا: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun bindSnack(s: SnackbarHostState) { snack = s }
    fun toast(msg: String) { val s = snack ?: return; launch { s.currentSnackbarData?.dismiss(); s.showSnackbar(msg) } }
    fun select(c: Cfg) = store.select(c.id)
    fun selectVpn(c: Cfg) = store.selectVpn(c.id)

    /**
     * A tap on a config in the DNS tab. While DNS is on, it moves to that
     * entry at once: the new entry is probed directly, then Windows is pointed
     * at it without putting the original DNS back in between.
     */
    fun pickDns(c: Cfg) {
        val was = store.state.value.selected
        store.select(c.id)
        val ds = DnsMode.status.value
        if (ds.on && c.id != was && !dnsBusy) startDns(Prefs.app.getBoolean("tcp", false))
    }

    /**
     * A tap on a config in the VPN tab. While the VPN is on, it switches to it
     * in place (Xray's outbound is swapped; the adapter, routes and kill
     * switch stay up): no moment with the real IP.
     */
    fun pickVpn(c: Cfg) {
        store.selectVpn(c.id)
        val xs = XrayWin.status.value
        if ((xs.on || xs.starting || xs.blocked) && c.id != xs.cfgId) {
            if (XrayConfig.problem(c.raw) != null) { toast(XrayConfig.problem(c.raw)!!); return }
            connectVpn(c.id)
            toast("رفتن به «${c.name}» بدون قطع شدن")
        }
    }

    private fun needAdmin(): Boolean {
        if (admin) return false
        toast("X1 بدون دسترسی Administrator باز شده؛ از بالای صفحه «اجرای دوباره با دسترسی ادمین» را بزنید")
        return true
    }

    suspend fun refresh(id: String) {
        try {
            val n = store.refresh(id)
            toast(if (n > 0) "ساب به‌روز شد؛ $n تونل وایرگارد به تب وایرگارد اضافه شد" else "ساب به‌روز شد")
        } catch (e: Exception) {
            toast(e.message ?: "ساب دریافت نشد")
        }
    }

    /**
     * v2rayN-style real delay of a config (ms), -1 when it fails, or
     * Int.MIN_VALUE when Xray cannot run this link. Blocking.
     */
    fun realDelay(c: Cfg): Int {
        val out = try { XrayConfig.outbound(c.raw) } catch (_: Exception) { return Int.MIN_VALUE }
        return XrayWin.realDelay(out)
    }

    /**
     * Pings a ribbon's configs, 3 at a time. [vpn] (the VPN tab): Xray's real
     * delay, the same number v2rayN shows; DNS tab: the server's own reply time.
     */
    fun pingRibbon(ribbonId: String, vpn: Boolean = false) {
        val r = store.state.value.ribbons.firstOrNull { it.id == ribbonId } ?: return
        if (r.configs.isEmpty()) { toast("این ریبون کانفیگی ندارد"); return }
        r.configs.forEach { pings[it.id] = TESTING; pingTab[it.id] = if (vpn) 1 else 0 }
        if (!vpn) {
            launch { Pinger.many(r.configs.map { Pinger.target(it) }, pingGate) { id, ms -> pings[id] = ms } }
            return
        }
        // each test starts a small xray.exe of its own: a few at a time
        r.configs.forEach { c -> launch { pings[c.id] = pingGate.withPermit { pingVpn(c) } } }
    }

    /**
     * 0.1.2 (Android 0.4.4): one gate for every ping in the app (ping-all, a
     * tapped chip, the mini bar, WireGuard): at most 3 tests run at once,
     * whatever started them.
     */
    val pingGate = Semaphore(3)

    /** Re-pings one config (a tap on its ping chip); ignored while it is already being tested. */
    fun pingOne(c: Cfg, vpn: Boolean) {
        if (pings[c.id] == TESTING) return
        pings[c.id] = TESTING; pingTab[c.id] = if (vpn) 1 else 0
        launch {
            val ms = try {
                pingGate.withPermit { if (vpn) pingVpn(c) else Pinger.one(Pinger.target(c)) }
            } catch (e: Throwable) { pings[c.id] = Pinger.FAIL; throw e }
            pings[c.id] = ms
        }
    }

    /** Re-pings one WireGuard tunnel (a tap on its ping chip). */
    fun pingTunnel(t: WgTun) {
        if (pings[t.id] == TESTING) return
        pings[t.id] = TESTING
        launch {
            val ms = try { pingGate.withPermit { Pinger.one(wgTarget(t)) } } catch (e: Throwable) { pings[t.id] = Pinger.FAIL; throw e }
            pings[t.id] = ms
        }
    }

    private fun wgTarget(t: WgTun): Pinger.Target {
        val ep = Links.wgEndpoint(t.conf)
        val host = if (ep.startsWith("[")) ep.substringAfter('[').substringBefore(']') else ep.substringBeforeLast(':')
        return Pinger.Target(t.id, host, 0, Pinger.Mode.UDP)
    }

    /**
     * Nothing selected on connect: the config of this tab with the lowest
     * measured ping, else the first one (VPN: the first Xray can run).
     */
    fun autoPick(vpn: Boolean): Cfg? {
        val all = store.state.value.ribbons.flatMap { it.configs }.filter { !vpn || XrayConfig.problem(it.raw) == null }
        val tab = if (vpn) 1 else 0
        return all.filter { pingTab[it.id] == tab && (pings[it.id] ?: -1) >= 0 }.minByOrNull { pings[it.id]!! } ?: all.firstOrNull()
    }

    /** The VPN tab's ping of one config (real delay; a link Xray cannot run gets the plain server ping). */
    suspend fun pingVpn(c: Cfg): Int {
        val ms = withContext(Dispatchers.IO) { realDelay(c) }
        return if (ms == Int.MIN_VALUE) Pinger.one(Pinger.target(c)) else ms
    }

    fun pingTunnels() {
        val ts = store.state.value.tunnels
        ts.forEach { pings[it.id] = TESTING }
        launch { Pinger.many(ts.map { wgTarget(it) }, pingGate) { id, ms -> pings[id] = ms } }
    }

    /** Live ping of the connection that is on, and where it comes out. */
    var liveMs by mutableIntStateOf(TESTING)
    /** bumped by a tap on the live ping: pings again at once */
    var liveTick by mutableIntStateOf(0)
    var place by mutableStateOf<Geo.Place?>(null)
    /** the same, for the VPN tab (measured through Xray itself) */
    var vpnMs by mutableIntStateOf(TESTING)
    var vpnPlace by mutableStateOf<Geo.Place?>(null)

    // ---------------------------------------------------------------- connect

    suspend fun entryIp(c: Cfg): String? = withContext(Dispatchers.IO) {
        if (c.host.matches(Regex("""\d+\.\d+\.\d+\.\d+"""))) c.host else Store.resolve4(c.host)
    }

    /** Everything but [keep] goes off first: one connection at a time. */
    private suspend fun othersOff(keep: Int) = withContext(Dispatchers.IO) {
        if (keep != 2 && wg.status.value.upId.isNotEmpty()) wg.down()
        if (keep != 0 && (DnsMode.status.value.on || DnsMode.status.value.starting)) DnsMode.stop()
        // also a kill switch still holding after a drop or a crash: WireGuard and DNS need the internet open
        if (keep != 1 && (XrayWin.status.value.on || XrayWin.status.value.starting || XrayWin.status.value.blocked || app.xo.win.KillSwitch.active)) XrayWin.stop()
    }

    fun startDns(tcp: Boolean, auto: Boolean = false) = safe {
        if (needAdmin()) return@safe
        Crash.mark("DNS connect")
        if (auto) { startAuto(tcp); return@safe }
        // nothing selected: the fastest measured config, else the first one
        val (r, first) = store.cfg(store.state.value.selected)
            ?: autoPick(vpn = false)?.let { c -> store.select(c.id); toast("انتخاب خودکار: «${c.name}»"); store.cfg(c.id) }
            ?: run { toast("هنوز ساب یا کانفیگی اضافه نکرده‌اید"); return@safe }
        dnsBusy = true
        launch {
            // probe from this computer's own network: a tunnel still up would
            // activate the server's address instead and hide a blocked entry
            othersOff(0)
            // a session already on stays on while the new entry is probed (the probes ask the entry's IP
            // directly, not Windows' DNS): switching never puts the ISP's DNS back in between
            var why = ""
            // the chosen config first, then the rest of its ribbon: the first entry that activates and answers wins
            val tried = HashSet<String>()
            var pick: Pair<Cfg, String>? = null
            for (c in listOf(first) + r.configs.filter { it.id != first.id }) {
                val ip = entryIp(c) ?: continue
                if (!tried.add(ip + "|" + c.key)) continue
                if (tried.size > 8) break
                val err = Tests.entryWorks(ip, c.key, tcp)
                if (err == null) { pick = c to ip; break } else why = "$ip: $err"
            }
            val (c, ip) = pick ?: run {
                toast(if (tried.isEmpty()) "آدرس ${first.host} پیدا نشد" else "${tried.size} ورودی امتحان شد و هیچ‌کدام وصل نشد. آخرین خطا — $why" + entryHint(why))
                dnsBusy = false; return@launch
            }
            if (c.id != first.id) { store.select(c.id); toast("«${first.name}» جواب نداد؛ وصل شد به «${c.name}»") }
            othersOff(0)
            DnsMode.start(ip, c.key, "${r.name} · ${c.name}", r.hours, tcp)
            dnsBusy = false
        }
    }

    /** Auto: every entry of every ribbon, fastest DNS answer first; the first that activates wins. */
    private fun startAuto(tcp: Boolean) {
        val all = store.state.value.ribbons.flatMap { r -> r.configs.map { r to it } }
        if (all.isEmpty()) { toast("هنوز ساب یا کانفیگی اضافه نکرده‌اید"); return }
        dnsBusy = true
        launch {
            othersOff(0)
            var why = ""
            val cands = withContext(Dispatchers.IO) {
                coroutineScope {
                    // one probe per entry address; the activation key comes from its first config
                    val gate = Semaphore(3) // 3 at a time
                    val withIp = all.map { (r, c) -> async { gate.withPermit { Triple(r, c, entryIp(c)) } } }.awaitAll()
                        .filter { it.third != null }.distinctBy { it.third + "|" + it.second.key }
                    val byIp = withIp.map { it.third!! }.distinct()
                        .map { ip -> async { gate.withPermit { ip to Tests.dnsRtt(ip, tcp) } } }.awaitAll().toMap()
                    withIp.filter { (byIp[it.third] ?: -1) >= 0 }.sortedBy { byIp[it.third] }
                        .map { Triple(it, it.third!!, byIp[it.third]!!) }
                }
            }
            var pick: Triple<Triple<Ribbon, Cfg, String?>, String, Int>? = null
            for (c in cands.take(8)) {
                val err = Tests.entryWorks(c.second, c.first.second.key, tcp)
                if (err == null) { pick = c; break } else why = "${c.second}: $err"
            }
            val p = pick ?: run {
                toast(if (cands.isEmpty()) "هیچ ورودی‌ای به DNS جواب نداد" else "${minOf(cands.size, 8)} ورودی امتحان شد و هیچ‌کدام وصل نشد. آخرین خطا — $why" + entryHint(why))
                dnsBusy = false; return@launch
            }
            val (r, c, _) = p.first
            store.select(c.id)
            toast("خودکار: «${c.name}» · ${p.third}ms")
            othersOff(0)
            DnsMode.start(p.second, c.key, "${r.name} · ${c.name}", r.hours, tcp)
            dnsBusy = false
        }
    }

    fun stopDns() { launch { withContext(Dispatchers.IO) { DnsMode.stop() } } }

    fun startWg(t: WgTun) = safe {
        if (needAdmin()) return@safe
        Crash.mark("WireGuard connect")
        launch {
            othersOff(2)
            wg.up(t)
        }
    }

    fun stopWg() { launch { wg.down() } }

    fun startVpn() {
        if (needAdmin()) return
        val id = store.state.value.vpnSelected
        if (store.cfg(id) != null) { connectVpn(id); return }
        // nothing selected: the fastest measured config, else the first usable one
        val c = autoPick(vpn = true) ?: run {
            toast(if (store.state.value.ribbons.any { it.configs.isNotEmpty() }) "هیچ کانفیگی در VPN قابل استفاده نیست" else "هنوز ساب یا کانفیگی اضافه نکرده‌اید"); return
        }
        store.selectVpn(c.id)
        toast("انتخاب خودکار: «${c.name}»")
        connectVpn(c.id)
    }

    /** Starts Xray on [cfgId]; DNS and WireGuard go off first (one tunnel at a time). */
    private fun connectVpn(cfgId: String) = safe {
        Crash.mark("VPN connect")
        val (r, c) = store.cfg(cfgId) ?: run { toast("اول از ساب‌ها یک کانفیگ انتخاب کنید"); return@safe }
        val out = try {
            XrayConfig.outbound(c.raw).toString()
        } catch (e: Exception) {
            toast(e.message ?: "این کانفیگ در VPN کار نمی‌کند"); return@safe
        }
        vpnBusy = true
        launch {
            othersOff(1)
            XrayWin.start(vpnRequest(r.name, c, out))
            vpnBusy = false
        }
    }

    /** What a VPN start needs from the settings and the Store (0.1.2: overrides, learned sites, every server name). */
    private fun vpnRequest(ribbon: String, c: Cfg, out: String): VpnRequest {
        val st = store.state.value
        val now = System.currentTimeMillis()
        // expired learned sites go before they are used
        if (app.xo.xray.LearnedIr.prune(st.learnedIr, now) !== st.learnedIr) store.editLearned { app.xo.xray.LearnedIr.prune(it, now) }
        val ov = try { XrayConfig.Overrides.of(st.alwaysVpn, st.alwaysDirect) } catch (_: Exception) { XrayConfig.Overrides() }
        val learnOn = st.learnIr && iranDirect
        val names = st.ribbons.flatMap { it.configs }.filter { XrayConfig.supported(it.raw) }
            .mapNotNull { cfg -> try { XrayConfig.serverAddress(XrayConfig.outbound(cfg.raw)) } catch (_: Exception) { null } }
        return VpnRequest(c.id, "$ribbon · ${c.name}", c.host, out, iranDirect, killSwitch = killSwitch, blockQuic = blockQuic,
            serverNames = XrayConfig.serverDomains(names), alwaysVpn = st.alwaysVpn, alwaysDirect = st.alwaysDirect,
            learnIr = learnOn, learned = if (learnOn) app.xo.xray.LearnedIr.forConfig(store.state.value.learnedIr, now, ov) else emptyList())
    }

    /** Saves the "always VPN" / "always direct" lists; a running VPN reconnects with them. */
    fun changeOverrides(alwaysVpn: String, alwaysDirect: String) {
        store.setOverrides(alwaysVpn, alwaysDirect)
        val xs = XrayWin.status.value
        if (xs.on || xs.starting) reconnectVpn("استثناها ذخیره شد") else toast("استثناها ذخیره شد")
    }

    /** Turns learning Iranian sites on/off; a running VPN reconnects. */
    fun changeLearnIr(on: Boolean) {
        store.setLearnIr(on)
        reconnectVpn(if (on) "یادگیری خودکار روشن شد" else "یادگیری خودکار خاموش شد")
    }

    /** Forgets every learned Iranian site; applied on the next connect (a running VPN reconnects). */
    fun clearLearned() {
        store.clearLearned()
        val xs = XrayWin.status.value
        if (xs.on || xs.starting) reconnectVpn("سایت‌های یادگرفته پاک شد") else toast("سایت‌های یادگرفته پاک شد")
    }

    fun stopVpn() {
        vpnBusy = false
        launch { withContext(Dispatchers.IO) { XrayWin.stop() } }
    }

    /** Saves the setting; a running VPN reconnects with it. */
    fun changeIranDirect(on: Boolean) {
        iranDirect = on
        Prefs.app.putBoolean("iran_direct", on)
        val xs = XrayWin.status.value
        if (xs.on || xs.starting) {
            // reconnect with the new routing, on the config that is connected now
            connectVpn(if (store.cfg(xs.cfgId) != null) xs.cfgId else store.state.value.vpnSelected)
            toast(if (on) "سایت‌های ایرانی مستقیم؛ VPN دوباره وصل می‌شود" else "همه چیز از VPN؛ VPN دوباره وصل می‌شود")
        }
    }

    /** Saves the kill switch setting; a running VPN restarts with it. */
    fun changeKillSwitch(on: Boolean) {
        killSwitch = on
        Prefs.app.putBoolean("kill_switch", on)
        reconnectVpn(if (on) "کیل‌سوییچ روشن شد" else "کیل‌سوییچ خاموش شد")
    }

    fun changeBlockQuic(on: Boolean) {
        blockQuic = on
        Prefs.app.putBoolean("block_quic", on)
        reconnectVpn(if (on) "QUIC بسته شد" else "QUIC باز شد")
    }

    private fun reconnectVpn(msg: String) {
        val xs = XrayWin.status.value
        if (xs.on || xs.starting) {
            connectVpn(if (store.cfg(xs.cfgId) != null) xs.cfgId else store.state.value.vpnSelected)
            toast("$msg؛ VPN دوباره وصل می‌شود")
        }
    }

    /** The diagnostics report: copied to the clipboard and saved next to X1's data. */
    fun report() {
        if (reportBusy) return
        reportBusy = true
        launch {
            try {
                val (text, file) = withContext(Dispatchers.IO) { app.xo.win.Diag.collect() }
                val copied = try {
                    java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(text), null); true
                } catch (_: Throwable) { false }
                toast((if (copied) "گزارش کپی شد" else "گزارش ساخته شد") + (file?.let { " و در ${it.absolutePath} ذخیره شد" } ?: ""))
            } finally { reportBusy = false }
        }
    }

    val anyOn: Boolean get() = DnsMode.status.value.on || XrayWin.status.value.on || XrayWin.status.value.blocked || wg.status.value.upId.isNotEmpty()

    /** Turns everything off (DNS settings go back, WireGuard service removed). Blocking. */
    fun allOffBlocking() {
        try { DnsMode.stop() } catch (_: Throwable) {}
        try { XrayWin.stop() } catch (_: Throwable) {}
        try { kotlinx.coroutines.runBlocking { wg.down() } } catch (_: Throwable) {}
    }

    companion object { const val TESTING = -2 }
}

/** Port 80 of the entry is blocked: that is the user's network, not the app (known for some entries in Iran). */
fun entryHint(why: String) =
    if (why.contains("پورت ۸۰")) "\nورودی روی شبکه شما در دسترس نیست؛ ورودی دیگری از سرور ایران امتحان کنید" else ""
