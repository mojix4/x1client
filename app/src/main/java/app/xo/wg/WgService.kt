package app.xo.wg

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import com.wireguard.android.backend.GoBackend
import com.wireguard.android.backend.Tunnel
import com.wireguard.config.Config
import java.io.BufferedReader
import java.io.StringReader

/**
 * Runs wireguard-go in its own process (":wg", see the manifest).
 *
 * Why: libv2ray.aar (the VPN tab) and wireguard-go are two separately built Go
 * runtimes. Go does not support two runtimes in one process; on Android they
 * fight over signal handlers and the TLS slot and the app dies with a native
 * SIGSEGV, which no Kotlin try/catch can stop. Keeping GoBackend (libwg-go.so)
 * out of the main process, where libgojni.so lives, keeps one runtime per
 * process. The UI talks to this service through a Messenger.
 */
class WgService : Service() {
    companion object {
        const val UP = 1
        const val DOWN = 2
        const val STATS = 3

        // one backend per process: it remembers the running tunnel even if the UI unbinds and binds again
        private var backend: GoBackend? = null
        private var current: Tun? = null
        private var upId = ""
    }

    private class Tun(val n: String) : Tunnel {
        override fun getName() = n
        override fun onStateChange(newState: Tunnel.State) {}
    }

    private lateinit var thread: HandlerThread
    private lateinit var messenger: Messenger

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("xo-wg").apply { start() }
        messenger = Messenger(object : Handler(thread.looper) {
            override fun handleMessage(msg: Message) {
                val out = Bundle()
                try {
                    when (msg.what) {
                        UP -> up(msg.data.getString("id") ?: "", msg.data.getString("conf") ?: "", out)
                        DOWN -> down(out)
                        STATS -> stats(out)
                    }
                } catch (e: Throwable) {
                    out.putString("note", e.message ?: e.javaClass.simpleName)
                }
                out.putString("upId", upId)
                val reply = Message.obtain(null, msg.what, msg.arg1, 0).apply { data = out }
                try { msg.replyTo?.send(reply) } catch (_: Exception) {}
            }
        })
    }

    private fun be(): GoBackend = backend ?: GoBackend(applicationContext).also { backend = it }

    private fun up(id: String, conf: String, out: Bundle) {
        val b = be()
        try { current?.let { b.setState(it, Tunnel.State.DOWN, null) } } catch (_: Exception) {}
        current = null; upId = ""
        // 0.5.2: X1 stays inside its WireGuard tunnel (0.5.0 left it out), so the live ping is WireGuard's own
        val cfg = Config.parse(BufferedReader(StringReader(conf)))
        // interface names: letters, digits, _=+.- and at most 15 chars
        val tun = Tun("xo" + id.filter { it.isLetterOrDigit() }.take(10))
        b.setState(tun, Tunnel.State.UP, cfg)
        current = tun; upId = id
    }

    private fun down(@Suppress("UNUSED_PARAMETER") out: Bundle) {
        try { current?.let { be().setState(it, Tunnel.State.DOWN, null) } } catch (_: Exception) {}
        current = null; upId = ""
    }

    private fun stats(out: Bundle) {
        val c = current ?: return
        val b = be()
        // the system (or another VPN) may have taken the tunnel down
        if (b.getState(c) != Tunnel.State.UP) { current = null; upId = ""; return }
        val st = b.getStatistics(c)
        var hs = 0L
        for (k in st.peers()) st.peer(k)?.let { hs = maxOf(hs, it.latestHandshakeEpochMillis()) }
        out.putLong("rx", st.totalRx()); out.putLong("tx", st.totalTx()); out.putLong("hs", hs)
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        thread.quitSafely()
        super.onDestroy()
    }
}
