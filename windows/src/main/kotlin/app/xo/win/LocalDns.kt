package app.xo.win

import app.xo.dns.DnsWire
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * X1's own DNS forwarder on 127.0.0.1:53 (UDP and TCP), used for the TCP
 * mode: Windows asks it, and it sends each question on to the entry, over TCP
 * when [forceTcp] or after several UDP failures in a row (the same rule as the
 * Android app's DNS VPN). Without TCP mode Windows asks the entry directly and
 * this is not running.
 */
class LocalDns(private val entry: String, private val forceTcp: Boolean, private val onQuery: (ok: Boolean, tcp: Boolean) -> Unit) {
    private var udp: DatagramSocket? = null
    private var tcpSrv: ServerSocket? = null
    private val pool = Executors.newFixedThreadPool(16) { r -> Thread(r, "x1-dns").apply { isDaemon = true } }
    private val udpFails = AtomicInteger(0)
    @Volatile var autoTcp = false
        private set
    @Volatile private var running = false

    val usingTcp get() = forceTcp || autoTcp

    /** Throws when 127.0.0.1:53 is taken by something else. */
    fun start() {
        val lo = InetAddress.getByName("127.0.0.1")
        val u = DatagramSocket(null).apply { reuseAddress = false; bind(InetSocketAddress(lo, 53)) }
        val t = try { ServerSocket().apply { bind(InetSocketAddress(lo, 53), 64) } } catch (e: Exception) { u.close(); throw e }
        udp = u; tcpSrv = t; running = true
        Thread({
            val buf = ByteArray(4096)
            while (running) {
                val p = DatagramPacket(buf, buf.size)
                try { u.receive(p) } catch (_: Exception) { if (!running) break else continue }
                val q = buf.copyOf(p.length)
                val from = p.socketAddress
                pool.execute {
                    val r = forward(q)
                    onQuery(r != null, usingTcp)
                    if (r != null) try { u.send(DatagramPacket(r, r.size, from)) } catch (_: Exception) {}
                }
            }
        }, "x1-dns-udp").apply { isDaemon = true; start() }
        Thread({
            while (running) {
                val s = try { t.accept() } catch (_: Exception) { if (!running) break else continue }
                pool.execute {
                    try {
                        s.use { c ->
                            c.soTimeout = 8000
                            val i = DataInputStream(c.getInputStream())
                            val o = DataOutputStream(c.getOutputStream())
                            while (true) {
                                val n = try { i.readUnsignedShort() } catch (_: Exception) { break }
                                val q = ByteArray(n); i.readFully(q)
                                // a TCP question always goes on over TCP (it is usually a truncated UDP answer asked again)
                                val r = try { DnsWire.tcp(entry, q, 5000) } catch (_: Exception) { null }
                                onQuery(r != null, true)
                                if (r == null) break
                                o.writeShort(r.size); o.write(r); o.flush()
                            }
                        }
                    } catch (_: Exception) {}
                }
            }
        }, "x1-dns-tcp").apply { isDaemon = true; start() }
    }

    private fun forward(q: ByteArray): ByteArray? {
        if (!usingTcp) {
            try {
                val r = DnsWire.udp(entry, q, 3000)
                udpFails.set(0)
                // a truncated answer is asked again over TCP
                if (r != null && (r.size < 3 || (r[2].toInt() and 0x02) == 0)) return r
            } catch (_: Exception) {
                if (udpFails.incrementAndGet() >= 3) autoTcp = true
            }
        }
        return try { DnsWire.tcp(entry, q, 5000) } catch (_: Exception) { null }
    }

    fun stop() {
        running = false
        try { udp?.close() } catch (_: Exception) {}
        try { tcpSrv?.close() } catch (_: Exception) {}
        pool.shutdownNow()
    }

    fun resetAuto() { autoTcp = false; udpFails.set(0) }
}
