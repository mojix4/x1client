package app.xo

import android.app.Application
import android.os.Build
import app.xo.data.Store
import app.xo.dns.DnsVpnService
import app.xo.dns.PrivateDns
import app.xo.wg.Wg
import java.io.File

class XoApp : Application() {
    lateinit var store: Store
    lateinit var wg: Wg

    override fun onCreate() {
        super.onCreate()
        // 0.4.9: which unblocker entries take signed activation (see DnsVpnService.activate)
        app.xo.dns.DnsVpnService.actPrefs = getSharedPreferences("xo_act", MODE_PRIVATE)
        val proc = processName()
        // 0.4.5: the ":vpn" process runs the Go core; what Go prints before dying (panic,
        // fatal error) goes to stderr, which Android throws away. Keep it in a file.
        if (proc.endsWith(":vpn")) Crash.captureStderr(this)
        Crash.install(this, proc)
        // the ":wg" and ":vpn" processes only run WireGuard / Xray: none of the app's state lives
        // there (xo.json is written only here), and their DnsVpnService.status is always "off",
        // so they must not touch Private DNS
        if (proc != packageName) return
        store = Store(this)
        wg = Wg(this)
        wg.split = { store.state.value.split }
        app.xo.xray.Xray.init(this, store)
        // 0.5.1: X1 stays outside its own tunnels, so a filtered sub server is tried again through the running Xray VPN
        store.other = { fetch ->
            val xs = app.xo.xray.Xray.status.value
            if (xs.on && xs.socksPort > 0) fetch(java.net.Proxy(java.net.Proxy.Type.SOCKS, java.net.InetSocketAddress("127.0.0.1", xs.socksPort))) else null
        }
        // 0.4.6: a screen hang (ANR) is saved with where it stuck, and shown on the next start
        Crash.watchHangs(this)
        // a crash or a forced stop left Private DNS changed: put it back
        if (!DnsVpnService.status.value.on) PrivateDns.restore(this)
    }

    private fun processName(): String = try {
        if (Build.VERSION.SDK_INT >= 28) getProcessName()
        else File("/proc/self/cmdline").readText().trim('\u0000', ' ', '\n')
    } catch (_: Exception) {
        packageName
    }
}
