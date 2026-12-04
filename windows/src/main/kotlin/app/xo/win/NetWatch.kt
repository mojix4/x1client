package app.xo.win

import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * A fingerprint of the active networks: which adapters are up and their
 * IPv4 addresses. When it changes (Wi-Fi to cable, another hotspot) the
 * public address probably changed too, so the entry needs activating again.
 */
object NetWatch {
    fun signature(): String = try {
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && !it.isVirtual && !ours(it.name + " " + (it.displayName ?: "")) && !tunAddr(it) }
            .map { n -> n.name + "=" + n.inetAddresses.toList().filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }.sorted().joinToString(",") }
            .filter { !it.endsWith("=") }
            .sorted().joinToString(";")
    } catch (_: Exception) {
        ""
    }

    /**
     * WireGuard's adapters. 0.1.2: Wintun adapters count (another program's TUN
     * coming and going is a network change for X1); X1's own TUN is left out
     * by its address ([tunAddr]) instead of by name.
     */
    fun ours(name: String): Boolean = name.lowercase().let { it.contains("wireguard") }

    private fun tunAddr(n: NetworkInterface) = n.inetAddresses.toList().any { it.hostAddress?.startsWith("172.19.0.") == true }
}
