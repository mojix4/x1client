package app.xo.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.xo.data.Cfg
import app.xo.data.Links
import app.xo.data.Geo
import app.xo.data.Pinger
import app.xo.data.Ribbon
import app.xo.data.Store
import app.xo.data.WgTun
import app.xo.wg.Wg
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.sync.withPermit

/** What the screens need from the activity. */
abstract class Vm {
    abstract val store: Store
    abstract val wg: Wg
    var dnsBusy by mutableStateOf(false)
    var vpnBusy by mutableStateOf(false)
    /** 0 DNS, 1 VPN, 2 WireGuard; 0.4.5: the app opens on the VPN tab */
    var tab by mutableIntStateOf(1)
    var settingsOpen by mutableStateOf(false)
    /** Settings: Iranian sites skip the VPN (Xray routing). */
    var iranDirect by mutableStateOf(true)
    /** Settings: order each ribbon's configs by ping (best first, no answer last). */
    var sortByPing by mutableStateOf(true)
    /** id -> ms; Pinger.FAIL for no answer, TESTING while it runs. */
    val pings = mutableStateMapOf<String, Int>()
    /** id -> tab whose ping is in [pings] (0 DNS, 1 VPN): the two tabs measure different things. */
    val pingTab = HashMap<String, Int>()
    private var snack: SnackbarHostState? = null

    abstract fun launch(block: suspend CoroutineScope.() -> Unit)
    /**
     * v2rayNG-style real delay of a config (ms), -1 when it fails, or
     * Int.MIN_VALUE when Xray cannot run this link. Measured in the ":vpn" process (0.4.5).
     */
    abstract suspend fun realDelay(c: Cfg): Int

    /** Runs a UI action; an exception becomes a message instead of a crash. */
    fun safe(block: () -> Unit) {
        try { block() } catch (e: Throwable) {
            dnsBusy = false; vpnBusy = false
            toast("خطا: ${e.message ?: e.javaClass.simpleName}")
        }
    }
    abstract suspend fun entryIp(c: Cfg): String?
    abstract fun startDns(tcp: Boolean, auto: Boolean = false)
    abstract fun stopDns()
    abstract fun startWg(t: WgTun)
    abstract fun stopWg()
    abstract fun startVpn()
    abstract fun stopVpn()
    /** Saves the setting; a running VPN reconnects with it. */
    abstract fun changeIranDirect(on: Boolean)
    /** Saves the sort-by-ping setting; lists re-order at once, nothing reconnects. */
    abstract fun changeSortByPing(on: Boolean)
    /** Saves the "always VPN" / "always direct" lists; a running VPN reconnects with them. */
    abstract fun changeOverrides(alwaysVpn: String, alwaysDirect: String)
    /** 0.4.4: turns learning Iranian sites on/off; a running VPN reconnects. */
    abstract fun changeLearnIr(on: Boolean)
    /** 0.4.4: forgets every learned Iranian site; a running VPN reconnects. */
    abstract fun clearLearned()

    fun bindSnack(s: SnackbarHostState) { snack = s }
    fun toast(msg: String) { val s = snack ?: return; launch { s.currentSnackbarData?.dismiss(); s.showSnackbar(msg) } }
    fun select(c: Cfg) = store.select(c.id)
    fun selectVpn(c: Cfg) = store.selectVpn(c.id)

    /** 0.4.6: a tap on a config in the DNS tab; while DNS is on it moves to that config right away (like Windows). */
    fun pickDns(c: Cfg, tcp: Boolean) {
        val was = store.state.value.selected
        store.select(c.id)
        val ds = app.xo.dns.DnsVpnService.status.value
        if (ds.on && c.id != was && !dnsBusy) startDns(tcp, auto = false)
    }

    /**
     * 0.4.6: a tap on a config in the VPN tab. While the VPN is on it switches
     * to it right away: the new tunnel is made before the old one closes, so
     * nothing goes out on the real network in between (like Windows).
     */
    fun pickVpn(c: Cfg) {
        store.selectVpn(c.id)
        val xs = app.xo.xray.Xray.status.value
        if ((xs.on || xs.starting) && c.id != xs.cfgId) {
            switchVpn(c.id)
            toast("رفتن به «${c.name}» بدون قطع شدن")
        }
    }

    /** Connects the VPN tab to [cfgId] (replaces a running session in place). */
    abstract fun switchVpn(cfgId: String)

    suspend fun refresh(id: String) {
        try {
            val n = store.refresh(id)
            toast(if (n > 0) "ساب به‌روز شد؛ $n تونل وایرگارد به تب وایرگارد اضافه شد" else "ساب به‌روز شد")
        } catch (e: Exception) {
            toast(e.message ?: "ساب دریافت نشد")
        }
    }

    /**
     * One gate for every ping in the app (ping-all, a tapped chip, the mini
     * bar, WireGuard): at most 3 tests run at once, whatever started them.
     */
    val pingGate = kotlinx.coroutines.sync.Semaphore(3)

    /**
     * Pings a ribbon's configs. [vpn] (the VPN tab): Xray's real delay, the
     * same number v2rayNG shows; DNS tab: the server's own reply time.
     */
    fun pingRibbon(ribbonId: String, vpn: Boolean = false) {
        val r = store.state.value.ribbons.firstOrNull { it.id == ribbonId } ?: return
        if (r.configs.isEmpty()) { toast("این ریبون کانفیگی ندارد"); return }
        r.configs.forEach { pings[it.id] = TESTING; pingTab[it.id] = if (vpn) 1 else 0 }
        if (!vpn) {
            launch { Pinger.many(r.configs.map { Pinger.target(it) }, pingGate) { id, ms -> pings[id] = ms } }
            return
        }
        // each test starts a small Xray core of its own: a few at a time
        r.configs.forEach { c -> launch { pings[c.id] = pingGate.withPermit { pingVpn(c) } } }
    }

    /** 0.4.4: re-pings one config (a tap on its ping chip); ignored while it is already being tested. */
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

    /** 0.4.4: re-pings one WireGuard tunnel (a tap on its ping chip). */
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
     * The order a ribbon's configs are shown in on a tab ([vpn] = the VPN tab).
     * Sort-by-ping off, or a ping round of this ribbon still running on this
     * tab: the subscription's own order, so the list never jumps mid-test.
     * Otherwise: configs measured on this tab first, best ping first; configs
     * that gave no answer ([Pinger.FAIL]) last; ones never measured on this
     * tab keep their subscription order in between. The sort is stable.
     */
    fun displayConfigs(r: Ribbon, vpn: Boolean): List<Cfg> {
        if (!sortByPing) return r.configs
        val tab = if (vpn) 1 else 0
        fun ms(c: Cfg): Int? = if (pingTab[c.id] == tab) pings[c.id] else null
        if (r.configs.any { ms(it) == TESTING }) return r.configs
        return r.configs.sortedWith(
            compareBy(
                { c: Cfg -> when { ms(c) == null -> 1; ms(c) == Pinger.FAIL -> 2; else -> 0 } },
                { c: Cfg -> ms(c)?.takeIf { it >= 0 } ?: Int.MAX_VALUE }
            )
        )
    }

    /**
     * Nothing selected on connect: the config of this tab with the lowest
     * measured ping, else the first one (VPN: the first Xray can run).
     */
    fun autoPick(vpn: Boolean): Cfg? {
        val all = store.state.value.ribbons.flatMap { it.configs }
            .filter { !vpn || app.xo.xray.XrayConfig.problem(it.raw) == null }
        return app.xo.data.AutoPick.pick(all, if (vpn) 1 else 0, { pings[it] }, { pingTab[it] })
    }

    /** The VPN tab's ping of one config (real delay; a link Xray cannot run gets the plain server ping). */
    suspend fun pingVpn(c: Cfg): Int {
        val ms = realDelay(c)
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

    companion object { const val TESTING = -2 }
}

