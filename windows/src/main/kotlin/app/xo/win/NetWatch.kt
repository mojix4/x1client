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
            .filter { it.isUp && !it.isLoopback && !it.isVirtual && !ours(it.name + " " + (it.displayName ?: "")) }
            .map { n -> n.name + "=" + n.inetAddresses.toList().filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }.sorted().joinToString(",") }
            .filter { !it.endsWith("=") }
            .sorted().joinToString(";")
    } catch (_: Exception) {
        ""
    }

    fun ours(name: String): Boolean = name.lowercase().let { it.contains("wintun") || it.contains("wireguard") || it.contains("x1") }
}
