package app.xo.wg

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import app.xo.data.Split
import app.xo.data.WgTun
import app.xo.dns.Saved
import com.wireguard.config.Config
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.StringReader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

data class WgStatus(val upId: String = "", val busy: Boolean = false, val rx: Long = 0, val tx: Long = 0, val handshake: Long = 0, val note: String = "")

/**
 * The WireGuard tab, on the official wireguard-go backend (same engine as the
 * WireGuard app). The backend itself runs in [WgService], in its own process;
 * this is the UI side and never loads libwg-go.so.
 */
class Wg(ctx: Context) {
    private val app = ctx.applicationContext
    val status = MutableStateFlow(WgStatus())

    private var remote: Messenger? = null
    private var bound: CompletableDeferred<Messenger>? = null
    private val seq = AtomicInteger(1)
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<Bundle>>()
    private val replies = Messenger(object : Handler(Looper.getMainLooper()) {
        override fun handleMessage(msg: Message) { waiting.remove(msg.arg1)?.complete(msg.data ?: Bundle()) }
    })

    private val conn = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val m = Messenger(service); remote = m; bound?.complete(m)
        }
        override fun onServiceDisconnected(name: ComponentName?) {
            // the :wg process died, and the tunnel with it
            remote = null; bound = null
            waiting.values.forEach { it.complete(Bundle().apply { putString("note", "سرویس وایرگارد بسته شد") }) }
            waiting.clear()
            if (status.value.upId.isNotEmpty() || status.value.busy) status.value = WgStatus(note = "وایرگارد قطع شد")
        }
    }

    companion object {
        /** Checks a .conf. Returns null when fine, else the parser's message. */
        fun check(conf: String): String? = try {
            Config.parse(BufferedReader(StringReader(conf))); null
        } catch (e: Exception) {
            e.message ?: "فایل وایرگارد درست نیست"
        }
    }

    private suspend fun service(): Messenger? {
        remote?.let { return it }
        val d = withContext(Dispatchers.Main) {
            bound ?: CompletableDeferred<Messenger>().also { def ->
                bound = def
                val ok = try {
                    app.bindService(Intent(app, WgService::class.java), conn, Context.BIND_AUTO_CREATE)
                } catch (_: Exception) { false }
                if (!ok) { bound = null; def.completeExceptionally(IllegalStateException("سرویس وایرگارد باز نشد")) }
            }
        }
        return try { withTimeoutOrNull(10_000) { d.await() } } catch (_: Exception) { null }
    }

    private suspend fun call(what: Int, data: Bundle = Bundle(), timeoutMs: Long = 30_000): Bundle? {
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

    /** 0.5.7: the split tunnel to put into the running conf (set by XoApp from the Store). */
    var split: () -> Split = { Split() }

    suspend fun up(t: WgTun) {
        status.value = status.value.copy(busy = true, note = "")
        val conf = Split.wgConf(t.conf, split(), app.packageName)
        val r = call(WgService.UP, Bundle().apply { putString("id", t.id); putString("conf", conf) })
        status.value = when {
            r == null -> WgStatus(note = "وایرگارد جواب نداد")
            (r.getString("upId") ?: "") == t.id -> { remember(true); WgStatus(upId = t.id) }
            else -> WgStatus(note = r.getString("note") ?: "وایرگارد روشن نشد")
        }
    }

    suspend fun down() {
        // never start the :wg process just to turn nothing off
        if (remote == null && status.value.upId.isEmpty()) { status.value = WgStatus(); return }
        call(WgService.DOWN, timeoutMs = 15_000)
        remember(false)
        status.value = WgStatus()
    }

    /** Traffic and last handshake of the running tunnel; also notices a tunnel that went down. */
    suspend fun poll() {
        if (status.value.upId.isEmpty()) return
        val r = call(WgService.STATS, timeoutMs = 5_000) ?: return
        val id = r.getString("upId") ?: ""
        if (id.isEmpty()) { if (!status.value.busy) status.value = WgStatus(note = r.getString("note") ?: ""); return }
        status.value = status.value.copy(upId = id, rx = r.getLong("rx"), tx = r.getLong("tx"), handshake = r.getLong("hs"))
    }

    /** At start-up: a tunnel may still be running in the :wg process from before. */
    suspend fun sync() {
        if (!Saved.prefs(app).getBoolean("wg_on", false)) return
        val r = call(WgService.STATS, timeoutMs = 5_000) ?: return
        val id = r.getString("upId") ?: ""
        if (id.isNotEmpty()) status.value = WgStatus(upId = id, rx = r.getLong("rx"), tx = r.getLong("tx"), handshake = r.getLong("hs"))
        else remember(false)
    }

    private fun remember(on: Boolean) = Saved.prefs(app).edit().putBoolean("wg_on", on).apply()
}
