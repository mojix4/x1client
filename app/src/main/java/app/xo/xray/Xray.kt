package app.xo.xray

import android.content.BroadcastReceiver
import app.xo.Alerts
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import androidx.core.content.ContextCompat
import app.xo.data.Store
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * 0.4.5: the UI side of the VPN tab. XrayVpnService and the Go core run in the
 * ":vpn" process; this object lives in the UI process and never loads
 * libgojni. Status comes by broadcast (and the status file at start-up);
 * pings and the core version go through [XrayCtl] by Messenger, the same way
 * [app.xo.wg.Wg] talks to the ":wg" process. If the ":vpn" process dies while
 * a session is up, [status] turns off with a short note instead of the app crashing.
 */
object Xray {
    private val _status = MutableStateFlow(XrayStatus())
    val status: StateFlow<XrayStatus> = _status

    private lateinit var app: Context
    private var store: Store? = null
    @Volatile private var ready = false
    /** Set at start-up when the status file says a session was up: the first answer from ":vpn" confirms or clears it. */
    @Volatile private var checkOnConnect = false

    private var remote: Messenger? = null
    private var bound: CompletableDeferred<Messenger>? = null
    private val seq = AtomicInteger(1)
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<Bundle>>()
    private val main = Handler(Looper.getMainLooper())
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.Main)
    private val replies by lazy {
        Messenger(object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) { waiting.remove(msg.arg1)?.complete(msg.data ?: Bundle()) }
        })
    }

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val m = Messenger(service); remote = m; bound?.complete(m)
            // a fresh ":vpn" process (or the same one again): ask what it is doing
            ask()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            // the ":vpn" process died (a native crash in the Go core, or the system killed it)
            remote = null; bound = null
            waiting.values.forEach { it.complete(Bundle().apply { putString("err", "dead") }) }
            waiting.clear()
            val was = _status.value
            val next = XrayStatus.afterProcessDeath(was)
            // 0.4.9: a session that was up is gone without the user turning it off
            if (was.on) Alerts.vpnDropped(app, was.lockdown)
            if (next != _status.value) {
                _status.value = next
                XrayIpc.writeStatusFile(app, next)
            }
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                XrayIpc.ACTION_STATUS -> {
                    val s = XrayStatus.fromJson(intent.getStringExtra(XrayIpc.EXTRA))
                    if (s.on) Alerts.clear(context)
                    _status.value = s
                    if (s.active) main.post { bind() }
                }
                XrayIpc.ACTION_LEARNED -> takeLearned()
            }
        }
    }

    /** UI process start-up. */
    fun init(ctx: Context, store: Store) {
        if (ready) return
        app = ctx.applicationContext
        this.store = store
        val f = IntentFilter().apply { addAction(XrayIpc.ACTION_STATUS); addAction(XrayIpc.ACTION_LEARNED) }
        try { ContextCompat.registerReceiver(app, receiver, f, ContextCompat.RECEIVER_NOT_EXPORTED) } catch (_: Throwable) {}
        ready = true
        takeLearned()
        // a session may be running in the ":vpn" process from before (or died there while the UI was away)
        val last = XrayIpc.readStatusFile(app)
        if (last != null && last.active) {
            _status.value = last
            checkOnConnect = true
            bind()
        }
    }

    /** Sites the ":vpn" process learned go into xo.json (the UI is its only writer). */
    fun takeLearned() {
        val st = store ?: return
        val list = XrayIpc.takePending(app) ?: return
        st.editLearned { list }
    }

    /** [outbound] is the proxy outbound JSON from [XrayConfig.outbound]. */
    fun start(ctx: Context, cfgId: String, name: String, server: String, outbound: String, iranDirect: Boolean) {
        takeLearned()
        // a list already cut by expiry is what the next session starts from
        store?.let { st -> val now = System.currentTimeMillis(); st.editLearned { LearnedIr.prune(it, now) } }
        ctx.startService(
            Intent(ctx, XrayVpnService::class.java).setAction(XrayVpnService.ACTION_START)
                .putExtra("id", cfgId).putExtra("name", name).putExtra("server", server)
                .putExtra("outbound", outbound).putExtra("iran", iranDirect)
        )
        _status.value = XrayStatus(starting = true, cfgId = cfgId, cfgName = name, server = server, iranDirect = iranDirect)
        bind()
    }

    fun stop(ctx: Context) {
        if (!_status.value.active) return
        try {
            ctx.startService(Intent(ctx, XrayVpnService::class.java).setAction(XrayVpnService.ACTION_STOP))
        } catch (_: Exception) {
            // not allowed from the background (Android 8+)
        }
        _status.value = XrayStatus(iranDirect = _status.value.iranDirect)
    }

    /** "Forget learned sites": also what the running session has not handed over yet. */
    fun dropLearned() = XrayIpc.dropPending(app)

    /** Live ping through the running core (ms), or -1. */
    suspend fun measure(): Int = call(XrayCtl.MEASURE, timeoutMs = 20_000)?.takeIf { !it.containsKey("err") }?.getInt("ms", -1) ?: -1

    /** v2rayNG's real delay of one outbound, measured in the ":vpn" process (ms), or -1. */
    suspend fun realDelay(outbound: org.json.JSONObject): Int =
        call(XrayCtl.DELAY, Bundle().apply { putString("out", outbound.toString()) }, timeoutMs = 30_000)
            ?.takeIf { !it.containsKey("err") }?.getInt("ms", -1) ?: -1

    suspend fun version(@Suppress("UNUSED_PARAMETER") ctx: Context): String =
        call(XrayCtl.VERSION, timeoutMs = 10_000)?.getString("v") ?: ""

    private fun ask() {
        val m = remote ?: return
        val id = seq.getAndIncrement()
        val d = CompletableDeferred<Bundle>()
        waiting[id] = d
        scope.launch {
            val b = withTimeoutOrNull(10_000) { d.await() }
            waiting.remove(id)
            val s = b?.getString("s") ?: return@launch
            val got = XrayStatus.fromJson(s)
            val ui = _status.value
            _status.value = when {
                got.active -> got
                !ui.active -> ui
                // start-up found a session in the status file, but the ":vpn" process knows of none: it died
                checkOnConnect -> XrayStatus.afterProcessDeath(ui).also { XrayIpc.writeStatusFile(app, it) }
                // a session being started now: its own broadcast says how it went
                else -> ui
            }
            checkOnConnect = false
        }
        try { m.send(Message.obtain(null, XrayCtl.STATUS, id, 0).apply { replyTo = replies }) } catch (_: Exception) { waiting.remove(id) }
    }

    /** Binds to [XrayCtl] (starting the ":vpn" process if needed). Main thread. */
    private fun bind(): CompletableDeferred<Messenger> {
        bound?.let { return it }
        val def = CompletableDeferred<Messenger>()
        remote?.let { def.complete(it); return def }
        bound = def
        val ok = try { app.bindService(Intent(app, XrayCtl::class.java), conn, Context.BIND_AUTO_CREATE) } catch (_: Exception) { false }
        if (!ok) { bound = null; def.completeExceptionally(IllegalStateException("سرویس VPN باز نشد")) }
        return def
    }

    private suspend fun service(): Messenger? {
        remote?.let { return it }
        val d = withContext(Dispatchers.Main) { bind() }
        return try { withTimeoutOrNull(10_000) { d.await() } } catch (_: Exception) { null }
    }

    private suspend fun call(what: Int, data: Bundle = Bundle(), timeoutMs: Long): Bundle? {
        if (!ready) return null
        val m = service() ?: return null
        val id = seq.getAndIncrement()
        val d = CompletableDeferred<Bundle>()
        waiting[id] = d
        return try {
            m.send(Message.obtain(null, what, id, 0).apply { this.data = data; replyTo = replies })
            withTimeoutOrNull(timeoutMs) { d.await() }
        } catch (_: Exception) {
            null
        } finally {
            waiting.remove(id)
        }
    }
}
