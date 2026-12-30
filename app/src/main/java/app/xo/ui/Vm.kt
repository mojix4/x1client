package app.xo.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.xo.data.AutoSwitch
import app.xo.data.Cfg
import app.xo.data.Links
import app.xo.data.Geo
import app.xo.data.PingCache
import app.xo.data.PingSort
import app.xo.data.Pinger
import app.xo.data.Ribbon
import app.xo.data.Split
import app.xo.data.Store
import app.xo.data.Update
import app.xo.data.WgTun
import app.xo.wg.Wg
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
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
    /** 0.5.5: the 7-day usage chart on each sub (settings). */
    var usageChart by mutableStateOf(true)
    /** 0.4.8 Settings: ping the connected ribbon every this many minutes and move to the fastest; 0 = off. */
    var autoPingMin by mutableIntStateOf(0)
    /** 0.4.8 Settings: the auto-ping may move to a config with another exit IP (off: same exit IP only). */
    var autoAnyIp by mutableStateOf(false)
    /** 0.4.8: config id -> the exit IP it was seen to come out on (learned while connected). */
    val exitIps = HashMap<String, String>()
    /** 0.5.0: a newer release found on GitHub (null: none, or not checked yet) */
    var updateRel by mutableStateOf<Update.Rel?>(null)
    /** 0.5.0: download progress 0..100, or -1 when not downloading */
    var updatePct by mutableIntStateOf(-1)
    var updateBusy by mutableStateOf(false)
    /** 0.5.0: one line under the update card (up to date, an error, what is new) */
    var updateNote by mutableStateOf("")
    /** 0.5.0: looks for a newer APK on GitHub; [silent]: say nothing when there is none or it fails. */
    abstract fun checkUpdate(silent: Boolean)
    /** 0.5.0: downloads [updateRel] and hands it to Android's installer. */
    abstract fun installUpdate(viaVpn: Boolean = true)
    /** 0.5.6: the update can go two ways now (with the VPN, or without it), like v2rayN's with/without proxy. */
    open val updateTwoWays: Boolean get() = false
    /** id -> ms; Pinger.FAIL for no answer, TESTING while it runs. */
    val pings = mutableStateMapOf<String, Int>()
    /** id -> tab whose ping is in [pings] (0 DNS, 1 VPN): the two tabs measure different things. */
    val pingTab = HashMap<String, Int>()
    /** Real delay only (no server-ping fallback): what the auto-ping decides on. */
    val realPings = HashMap<String, Int>()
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
    /** 0.5.5: shows or hides the usage chart on the subs. */
    abstract fun changeUsageChart(on: Boolean)
    /** 0.4.8: saves the auto-ping interval (0 = off). */
    abstract fun changeAutoPing(min: Int)
    /** 0.4.8: saves whether the auto-ping may move to another exit IP. */
    abstract fun changeAutoAnyIp(on: Boolean)
    /** 0.4.8: remembers (and saves) the exit IP [cfgId] came out on. */
    abstract fun rememberExit(cfgId: String, ip: String)
    /** Saves the "always VPN" / "always direct" lists; a running VPN reconnects with them. */
    abstract fun changeOverrides(alwaysVpn: String, alwaysDirect: String)
    /** 0.5.7: saves the split tunnel; a running VPN or WireGuard tunnel reconnects with it. */
    abstract fun changeSplit(s: Split)
    /** 0.5.7: apps to pick from (id, label), sorted by label. Blocking. */
    abstract fun appList(): List<Pair<String, String>>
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
            val how = if (store.lastOther) "ساب از راه وی‌پی‌ان به‌روز شد" else "ساب به‌روز شد"
            toast(if (n > 0) "$how؛ $n تونل وایرگارد به تب وایرگارد اضافه شد" else how)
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
    /**
     * 0.5.6: before config pings: puts them on the phone's own network when a
     * VPN is up and lets them (Under), and says once when another app's VPN
     * does not, so they go through it.
     */
    open suspend fun beforePing() {}

    fun pingRibbon(ribbonId: String, vpn: Boolean = false) {
        val r = store.state.value.ribbons.firstOrNull { it.id == ribbonId } ?: return
        if (r.configs.isEmpty()) { toast("این ریبون کانفیگی ندارد"); return }
        r.configs.forEach { pings[it.id] = TESTING; pingTab[it.id] = if (vpn) 1 else 0 }
        if (vpn) launch { beforePing() }
        if (!vpn) {
            launch { beforePing(); Pinger.many(r.configs.map { Pinger.target(it) }, pingGate) { id, ms -> pings[id] = ms } }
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
            beforePing()
            val ms = try {
                pingGate.withPermit { if (vpn) pingVpn(c) else Pinger.one(Pinger.target(c)) }
            } catch (e: Throwable) { pings[c.id] = Pinger.FAIL; throw e }
            pings[c.id] = ms
        }
    }

    /**
     * 0.5.2: only the connected tunnel has a ping, and it is WireGuard's own:
     * the live line's number, measured through the tunnel. A tap measures it again.
     */
    fun pingTunnel(t: WgTun) { if (wg.status.value.upId == t.id) liveTick++ }

    /**
     * 0.5.3: the pings survive a restart (and, on Android, the screen being
     * rebuilt): [saved] is what [save] got last time; every change is saved again.
     */
    fun keepPings(saved: String?, save: (String) -> Unit) = launch {
        PingCache.decode(saved).forEach { (id, v) ->
            if (id !in pings) { pings[id] = v.first; pingTab[id] = v.second }
        }
        androidx.compose.runtime.snapshotFlow { pings.toMap() }.collectLatest { p ->
            delay(1500)
            val ids = store.state.value.ribbons.flatMap { r -> r.configs.map { it.id } }.toSet()
            save(PingCache.encode(p, HashMap(pingTab), ids))
        }
    }

    /** 0.5.3: sub ids whose usage was asked for lately (some servers send none). */
    private val usageAsked = HashMap<String, Long>()

    /** 0.5.3: keeps each sub's traffic and days left fresh: every 3 hours, quietly. */
    fun startUsage() = launch {
        while (true) {
            val now = System.currentTimeMillis()
            store.state.value.ribbons.filter { it.sub.isNotBlank() }.forEach { r ->
                val last = maxOf(r.usage.at, usageAsked[r.id] ?: 0)
                if (now - last < 3 * 3600_000L) return@forEach
                usageAsked[r.id] = now
                try { store.refreshUsage(r.id) } catch (e: CancellationException) { throw e } catch (_: Throwable) {}
            }
            delay(20 * 60_000L)
        }
    }

    /** Last order shown per ribbon and tab ("ribbonId|tab" -> config ids); kept while a test runs. */
    private val shownOrder = HashMap<String, List<String>>()

    /**
     * The order a ribbon's configs are shown in on a tab ([vpn] = the VPN tab).
     * Sort-by-ping off: the subscription's own order. Otherwise configs
     * measured on this tab first, best ping first; configs that gave no answer
     * ([Pinger.FAIL]) last; ones never measured on this tab keep their
     * subscription order in between (stable sort, [PingSort]).
     * While any config of the ribbon is being tested (ping-all or one tapped
     * chip) the order last shown is kept, so the list never jumps mid-test,
     * not even back to the subscription order; it re-sorts once the test ends.
     */
    fun displayConfigs(r: Ribbon, vpn: Boolean): List<Cfg> {
        if (!sortByPing) return r.configs
        val tab = if (vpn) 1 else 0
        val key = "${r.id}|$tab"
        fun ms(c: Cfg): Int? = if (pingTab[c.id] == tab) pings[c.id] else null
        if (r.configs.any { ms(it) == TESTING }) return PingSort.keep(r.configs, shownOrder[key])
        return PingSort.order(r.configs, ::ms).also { list -> shownOrder[key] = list.map { it.id } }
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
        realPings[c.id] = if (ms == Int.MIN_VALUE) Pinger.FAIL else ms
        // Real-delay measurement can fail for XHTTP/Hysteria2 even when the
        // config connects; fall back to the server-reply ping instead of
        // showing no ping for a working config.
        return if (ms == Int.MIN_VALUE || ms == Pinger.FAIL) Pinger.one(Pinger.target(c)) else ms
    }


    /**
     * 0.4.8: pings every config of [r] the way the VPN tab does and returns
     * when all are done (the list re-sorts then). A config whose test was cut
     * short counts as no answer, so the list never stays frozen.
     */
    suspend fun pingRibbonVpnNow(r: Ribbon) = coroutineScope {
        r.configs.forEach { pings[it.id] = TESTING; pingTab[it.id] = 1; realPings.remove(it.id) }
        r.configs.map { c ->
            async {
                try {
                    pings[c.id] = pingGate.withPermit { pingVpn(c) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    pings[c.id] = Pinger.FAIL
                } finally {
                    if (pings[c.id] == TESTING) pings[c.id] = Pinger.FAIL
                }
                Unit
            }
        }.awaitAll()
    }

    /** Waits until the VPN is up on [cfgId] with its SOCKS port; false after 25 s or if it went off. */
    private suspend fun waitVpnOn(cfgId: String): Boolean = withTimeoutOrNull(25_000) {
        // give the switch a moment to start before an "off" counts as a failure
        delay(1500)
        val st = app.xo.xray.Xray.status.first { (it.on && it.cfgId == cfgId && it.socksPort > 0) || !it.active }
        st.on
    } ?: false

    /**
     * 0.4.8: one auto-ping round. Pings the connected config's ribbon, then
     * moves to the fastest config if it is clearly faster
     * ([AutoSwitch.better]). Same exit IP only (unless [autoAnyIp]): a config
     * whose exit IP is not known yet is tried, its exit IP checked through the
     * new tunnel, and the VPN goes back at once if it differs (the config is
     * remembered and not tried again). Switching is make-before-break, so
     * nothing leaks in between. At most three tries per round.
     */
    suspend fun autoPingRound() {
        val xs = app.xo.xray.Xray.status.value
        if (!xs.on || vpnBusy) return
        val r = store.cfg(xs.cfgId)?.first ?: return
        if (r.configs.size < 2) return
        pingRibbonVpnNow(r)
        val now = app.xo.xray.Xray.status.value
        // the user switched, disconnected or turned it off meanwhile: leave it alone
        if (!now.on || now.cfgId != xs.cfgId || vpnBusy || autoPingMin <= 0) return
        val cur = xs.cfgId
        val curIp = exitIps[cur] ?: (if (now.socksPort > 0) Geo.viaSocks(now.socksPort)?.ip else null)?.also { rememberExit(cur, it) }
        val all = r.configs.filter { app.xo.xray.XrayConfig.problem(it.raw) == null }
            // a plain server ping says the server answers, not that the config works: decide on real delay only
            .map { AutoSwitch.Cand(it.id, realPings[it.id] ?: Pinger.FAIL, exitIps[it.id]) }
        val curMs = realPings[cur]
        // the current config answered the server ping but not the real test: one failed test is not worth a cut
        if (curMs == null || curMs < 0) { if ((pings[cur] ?: Pinger.FAIL) >= 0) return }
        for (cand in AutoSwitch.candidates(all, cur, curIp, autoAnyIp).take(3)) {
            if (!AutoSwitch.better(curMs, cand.ms)) break
            val c = store.cfg(cand.id)?.second ?: continue
            switchVpn(c.id)
            if (!waitVpnOn(c.id)) { switchVpn(cur); waitVpnOn(cur); continue }
            val st = app.xo.xray.Xray.status.value
            val ip = Geo.viaSocks(st.socksPort)?.ip
            if (ip != null) rememberExit(c.id, ip)
            if (!autoAnyIp && ip != curIp) {
                // another exit IP (or it could not be checked): back to where we were
                switchVpn(cur); waitVpnOn(cur); continue
            }
            store.selectVpn(c.id)
            toast("پینگ خودکار: رفتن به «${c.name}» (${cand.ms} ms)")
            return
        }
    }

    /**
     * 0.4.8: the timer behind the auto-ping setting. Runs while X1 is open
     * (the activity), only while the VPN tab is connected; a new connection
     * waits a full interval before its first round.
     */
    fun startAutoPing() = launch {
        var last = System.currentTimeMillis()
        var lastCfg = ""
        while (true) {
            delay(15_000)
            val xs = app.xo.xray.Xray.status.value
            val t = System.currentTimeMillis()
            if (autoPingMin <= 0 || !xs.on || vpnBusy) { last = t; lastCfg = xs.cfgId; continue }
            if (xs.cfgId != lastCfg) { last = t; lastCfg = xs.cfgId; continue }
            if (t - last < autoPingMin * 60_000L) continue
            try { autoPingRound() } catch (e: CancellationException) { throw e } catch (_: Throwable) {}
            last = System.currentTimeMillis()
            lastCfg = app.xo.xray.Xray.status.value.cfgId
        }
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
