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
    /** 0 DNS, 1 VPN, 2 WireGuard */
    var tab by mutableIntStateOf(0)
    var settingsOpen by mutableStateOf(false)
    /** Settings: Iranian sites skip the VPN (Xray routing). */
    var iranDirect by mutableStateOf(true)
    /** id -> ms; Pinger.FAIL for no answer, TESTING while it runs. */
    val pings = mutableStateMapOf<String, Int>()
    /** id -> tab whose ping is in [pings] (0 DNS, 1 VPN): the two tabs measure different things. */
    val pingTab = HashMap<String, Int>()
    private var snack: SnackbarHostState? = null

    abstract fun launch(block: suspend CoroutineScope.() -> Unit)
    /**
     * v2rayNG-style real delay of a config (ms), -1 when it fails, or
     * Int.MIN_VALUE when Xray cannot run this link. Blocking.
     */
    abstract fun realDelay(c: Cfg): Int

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

    fun bindSnack(s: SnackbarHostState) { snack = s }
    fun toast(msg: String) { val s = snack ?: return; launch { s.currentSnackbarData?.dismiss(); s.showSnackbar(msg) } }
    fun select(c: Cfg) = store.select(c.id)
    fun selectVpn(c: Cfg) = store.selectVpn(c.id)

    suspend fun refresh(id: String) {
        try {
            val n = store.refresh(id)
            toast(if (n > 0) "ساب به‌روز شد؛ $n تونل وایرگارد به تب وایرگارد اضافه شد" else "ساب به‌روز شد")
        } catch (e: Exception) {
            toast(e.message ?: "ساب دریافت نشد")
        }
    }

    /**
     * Pings a ribbon's configs. [vpn] (the VPN tab): Xray's real delay, the
     * same number v2rayNG shows; DNS tab: the server's own reply time.
     */
    fun pingRibbon(ribbonId: String, vpn: Boolean = false) {
        val r = store.state.value.ribbons.firstOrNull { it.id == ribbonId } ?: return
        if (r.configs.isEmpty()) { toast("این ریبون کانفیگی ندارد"); return }
        r.configs.forEach { pings[it.id] = TESTING; pingTab[it.id] = if (vpn) 1 else 0 }
        if (!vpn) {
            launch { Pinger.many(r.configs.map { Pinger.target(it) }) { id, ms -> pings[id] = ms } }
            return
        }
        // each test starts a small Xray core of its own: a few at a time
        val gate = kotlinx.coroutines.sync.Semaphore(3)
        r.configs.forEach { c -> launch { pings[c.id] = gate.withPermit { pingVpn(c) } } }
    }

    /**
     * Nothing selected on connect: the config of this tab with the lowest
     * measured ping, else the first one (VPN: the first Xray can run).
     */
    fun autoPick(vpn: Boolean): Cfg? {
        val all = store.state.value.ribbons.flatMap { it.configs }
            .filter { !vpn || app.xo.xray.XrayConfig.problem(it.raw) == null }
        val tab = if (vpn) 1 else 0
        return all.filter { pingTab[it.id] == tab && (pings[it.id] ?: -1) >= 0 }.minByOrNull { pings[it.id]!! }
            ?: all.firstOrNull()
    }

    /** The VPN tab's ping of one config (real delay; a link Xray cannot run gets the plain server ping). */
    suspend fun pingVpn(c: Cfg): Int {
        val ms = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { realDelay(c) }
        return if (ms == Int.MIN_VALUE) Pinger.one(Pinger.target(c)) else ms
    }


    fun pingTunnels() {
        val ts = store.state.value.tunnels
        ts.forEach { pings[it.id] = TESTING }
        launch {
            Pinger.many(ts.map {
                val ep = Links.wgEndpoint(it.conf)
                val host = if (ep.startsWith("[")) ep.substringAfter('[').substringBefore(']') else ep.substringBeforeLast(':')
                Pinger.Target(it.id, host, 0, Pinger.Mode.UDP)
            }) { id, ms -> pings[id] = ms }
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
