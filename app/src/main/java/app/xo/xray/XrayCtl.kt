package app.xo.xray

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import java.util.concurrent.Executors

/**
 * 0.4.5: the UI's line into the ":vpn" process. Everything that loads the Go
 * core (libgojni / libv2ray) happens in that process: the live ping through
 * the running core, the real-delay test of a config
 * (Libv2ray.measureOutboundDelay) and the core version. Same Messenger
 * pattern as WgService. Binding to it also lets the UI notice the process dying.
 */
class XrayCtl : Service() {
    companion object {
        const val STATUS = 1
        const val MEASURE = 2
        const val DELAY = 3
        const val VERSION = 4
    }

    private lateinit var thread: HandlerThread
    private lateinit var messenger: Messenger
    // real-delay tests each run a small core: at most 3 at once (the UI's gate is 3 too)
    private val pool = Executors.newFixedThreadPool(3)

    override fun onCreate() {
        super.onCreate()
        thread = HandlerThread("xo-xray-ctl").apply { start() }
        messenger = Messenger(object : Handler(thread.looper) {
            override fun handleMessage(msg: Message) {
                // the Message is recycled after this returns: copy what the answer needs
                val what = msg.what; val id = msg.arg1; val to = msg.replyTo
                val data = Bundle(msg.data)
                val work = Runnable {
                    val out = Bundle()
                    try {
                        when (what) {
                            STATUS -> out.putString("s", XrayVpnService.status.value.toJson())
                            MEASURE -> out.putInt("ms", XrayVpnService.measure())
                            DELAY -> out.putInt("ms", XrayVpnService.realDelay(this@XrayCtl, org.json.JSONObject(data.getString("out") ?: "{}")))
                            VERSION -> out.putString("v", XrayVpnService.version(this@XrayCtl))
                        }
                    } catch (e: Throwable) {
                        out.putString("err", e.message ?: e.javaClass.simpleName)
                    }
                    try { to?.send(Message.obtain(null, what, id, 0).apply { this.data = out }) } catch (_: Exception) {}
                }
                if (what == MEASURE || what == DELAY) pool.execute(work) else work.run()
            }
        })
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        pool.shutdownNow()
        thread.quitSafely()
        super.onDestroy()
    }
}
