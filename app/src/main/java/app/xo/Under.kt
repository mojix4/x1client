package app.xo

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import app.xo.data.Pinger
import java.net.InetAddress
import java.net.Socket

/**
 * 0.5.6: the phone's own network under a VPN. Config pings should measure the
 * phone's own way to a server, never another app's tunnel. Android lets an
 * app use the network under a VPN only when that VPN allows it (allowBypass);
 * v2rayNG and most others do not, and then only that app can leave X1 out
 * (v2rayNG: Per-app proxy, Bypass mode, tick X1), just as X1 leaves itself
 * out of its own Xray VPN.
 */
object Under {
    private fun cm(ctx: Context) = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    /** A VPN is the phone's way out now (X1's own or another app's). */
    fun vpnActive(ctx: Context): Boolean = try {
        val cm = cm(ctx)
        cm.activeNetwork?.let { cm.getNetworkCapabilities(it) }?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    } catch (_: Exception) { false }

    /** The non-VPN network with internet, while a VPN is up; null when no VPN is up. */
    fun network(ctx: Context): Network? = try {
        if (!vpnActive(ctx)) null else {
            val cm = cm(ctx)
            @Suppress("DEPRECATION")
            cm.allNetworks.firstOrNull { n ->
                cm.getNetworkCapabilities(n)?.let {
                    it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                        it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                } == true
            }
        }
    } catch (_: Exception) { null }

    /** The VPN lets X1 use [n] (a socket can be put on it). */
    private fun allowed(n: Network): Boolean = try {
        Socket().use { s -> n.bindSocket(s); true }
    } catch (_: Exception) { false }

    @Volatile private var checked = 0L
    @Volatile private var lastNet: Network? = null
    @Volatile private var lastOk = false

    /** Re-reads the networks at most every 15 s; sets [Pinger.around]. Off the main thread. */
    fun refresh(ctx: Context) {
        val now = System.currentTimeMillis()
        if (now - checked < 15_000) return
        checked = now
        val n = network(ctx)
        lastNet = n
        lastOk = n != null && allowed(n)
        Pinger.around = if (n != null && lastOk) object : Pinger.Around {
            override fun socket(): Socket = Socket().also { n.bindSocket(it) }
            override fun resolve(host: String): InetAddress = n.getAllByName(host).first()
        } else null
    }

    /** A VPN is up and config pings cannot get around it (they go through it). */
    fun stuckInside(): Boolean = lastNet != null && !lastOk
}
