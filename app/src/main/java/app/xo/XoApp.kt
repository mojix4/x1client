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
        val proc = processName()
        Crash.install(this, proc)
        // the ":wg" process only runs WireGuard: none of the app's state lives there,
        // and its DnsVpnService.status is always "off", so it must not touch Private DNS
        if (proc != packageName) return
        store = Store(this)
        wg = Wg(this)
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
