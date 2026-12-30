package app.xo.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Real latency of a server. A bare TCP connect is often answered by a box on
 * the way (a few ms, meaningless), so for TCP configs we open the connection
 * AND wait for the server's first reply: a TLS ServerHello for tls/reality
 * configs, an HTTP answer (or a close) otherwise. The number is the whole
 * time, like the "real delay" other apps show. UDP configs (Hysteria2, TUIC,
 * WireGuard) get an ICMP ping. -1 = no answer.
 */
object Pinger {
    const val FAIL = -1
    private val rnd = SecureRandom()

    data class Target(val id: String, val host: String, val port: Int, val mode: Mode, val sni: String = "")
    enum class Mode { TLS, PLAIN, UDP }

    fun target(c: Cfg): Target {
        val raw = c.raw
        val scheme = raw.substringBefore("://").lowercase()
        if (scheme in setOf("hysteria2", "hy2", "tuic")) return Target(c.id, c.host, c.port, Mode.UDP)
        var tls = scheme == "trojan"
        var sni = ""
        if (scheme == "vmess") {
            try {
                val j = JSONObject(Links.b64(raw.substringAfter("://").substringBefore('#')) ?: "{}")
                tls = j.optString("tls").let { it == "tls" || it == "reality" }
                sni = j.optString("sni").ifBlank { j.optString("host") }
            } catch (_: Exception) {}
        } else Links.split(raw)?.let { u ->
            val sec = u.query["security"] ?: ""
            if (sec == "tls" || sec == "reality" || sec == "xtls") tls = true
            if (sec == "none") tls = false
            sni = u.query["sni"] ?: u.query["peer"] ?: u.query["host"] ?: ""
        }
        return Target(c.id, c.host, c.port, if (tls) Mode.TLS else Mode.PLAIN, sni.ifBlank { c.host })
    }

    /**
     * 0.2.1: how pings leave this PC (set by the app): while a tunnel is up,
     * straight out of the real adapter, so the number is this computer's own
     * way to the server and not the tunnel's. Gets a block with the proxy and
     * source address to use (both null: the normal way).
     */
    @Volatile var direct: ((block: (java.net.Proxy?, InetAddress?) -> Int) -> Int)? = null

    suspend fun one(t: Target): Int = withContext(Dispatchers.IO) {
        val d = direct
        if (d != null) try { d { proxy, src -> oneVia(t, proxy, src) } } catch (_: Exception) { FAIL }
        else oneVia(t, null, null)
    }

    private fun oneVia(t: Target, proxy: java.net.Proxy?, src: InetAddress?): Int = when (t.mode) {
        Mode.UDP -> quic(t.host, t.port, src).takeIf { it >= 0 } ?: icmp(t.host, src)
        else -> {
            val ip = try { InetAddress.getByName(t.host) } catch (_: Exception) { null }
            if (ip == null) FAIL else {
                // best of two, so a slow first handshake does not decide it
                val a = probe(ip, t, proxy, src)
                val b = if (a >= 0) probe(ip, t, proxy, src) else FAIL
                listOf(a, b).filter { it >= 0 }.minOrNull() ?: icmp(ip.hostAddress ?: t.host, src)
            }
        }
    }

    /** Pings many, 3 at a time, calling [each] as results arrive. */
    /** Pings many, 3 at a time (or through the app's shared [gate]), calling [each] as results arrive. */
    suspend fun many(items: List<Target>, gate: Semaphore = Semaphore(3), each: (String, Int) -> Unit) = coroutineScope {
        items.map { t -> async { gate.withPermit { each(t.id, one(t)) } } }.awaitAll()
    }

    private fun probe(ip: InetAddress, t: Target, proxy: java.net.Proxy? = null, src: InetAddress? = null): Int = try {
        Socket(proxy ?: java.net.Proxy.NO_PROXY).use { s ->
            s.soTimeout = 4000
            if (proxy == null && src != null) s.bind(InetSocketAddress(src, 0))
            s.connect(InetSocketAddress(ip, t.port), 4000)
            s.tcpNoDelay = true
            // timed from the hello, not the connect: a middlebox can answer the TCP
            // handshake itself, but only the real server answers the hello. One round trip.
            val t0 = System.nanoTime()
            val hello = if (t.mode == Mode.TLS) clientHello(t.sni)
            else "HEAD / HTTP/1.1\r\nHost: ${t.sni}\r\nConnection: close\r\n\r\n".toByteArray()
            s.getOutputStream().apply { write(hello); flush() }
            s.getInputStream().read() // first byte back, or -1 when the server hangs up
            ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)
        }
    } catch (_: Exception) {
        FAIL
    }


    /**
     * UDP configs (Hysteria2/TUIC are QUIC): a QUIC long-header packet with a
     * grease version makes any QUIC server answer with Version Negotiation
     * (RFC 9000), so this times the real UDP port. ICMP alone is not enough:
     * many networks drop echo requests, which left working Hysteria2 configs
     * showing no ping. -1 = no answer.
     */
    fun quic(host: String, port: Int, src: InetAddress? = null): Int = try {
        val ip = InetAddress.getByName(host)
        java.net.DatagramSocket(null).use { s ->
            if (src != null) s.bind(InetSocketAddress(src, 0)) else s.bind(null)
            s.soTimeout = 3000
            val dcid = ByteArray(8).also { rnd.nextBytes(it) }
            val pkt = java.io.ByteArrayOutputStream()
            pkt.write(0xc0) // long header, Initial
            pkt.write(byteArrayOf(0x1a, 0x2a, 0x3a, 0x4a)) // grease version -> Version Negotiation
            pkt.write(dcid.size); pkt.write(dcid)
            pkt.write(0) // no source connection id
            val data = pkt.toByteArray()
            val t0 = System.nanoTime()
            s.send(java.net.DatagramPacket(data, data.size, ip, port))
            val buf = ByteArray(2048)
            val resp = java.net.DatagramPacket(buf, buf.size)
            s.receive(resp)
            if (resp.length > 0) ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1) else FAIL
        }
    } catch (_: Exception) {
        FAIL
    }

    /**
     * ICMP echo, best of three. On Windows the JDK's isReachable sends a real
     * ICMP echo (IcmpSendEcho, no admin needed), whatever the system language;
     * elsewhere (only for development) the ping command is used.
     */
    fun icmp(host: String, src: InetAddress? = null): Int = try {
        if (IS_WINDOWS) {
            val ip = InetAddress.getByName(host)
            // 0.2.1: from the real adapter while a tunnel is up (the kill switch then refuses it: no answer, never a fake one)
            val nif = src?.let { try { java.net.NetworkInterface.getByInetAddress(it) } catch (_: Exception) { null } }
            var best = FAIL
            repeat(3) {
                val t0 = System.nanoTime()
                if (if (nif != null) ip.isReachable(nif, 0, 2000) else ip.isReachable(2000)) {
                    val ms = ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)
                    if (best < 0 || ms < best) best = ms
                }
            }
            best
        } else {
            val p = ProcessBuilder("ping", "-c", "3", "-i", "0.3", "-W", "2", host).redirectErrorStream(true).start()
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor(8, TimeUnit.SECONDS)
            Regex("time[=<]([0-9.]+)").findAll(out).map { it.groupValues[1].toDouble() }.minOrNull()?.toInt()?.coerceAtLeast(1) ?: FAIL
        }
    } catch (_: Exception) {
        FAIL
    }

    private val IS_WINDOWS = System.getProperty("os.name").orEmpty().startsWith("Windows")

    /** Time to open a TCP connection; used for the live ping through a tunnel. */
    fun tcp(host: String, port: Int, timeout: Int = 3000): Int = try {
        Socket().use { s ->
            val t0 = System.nanoTime()
            s.connect(InetSocketAddress(host, port), timeout)
            ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)
        }
    } catch (_: Exception) {
        FAIL
    }

    /** A plain TLS 1.3/1.2 ClientHello, enough for any server to answer with a ServerHello. */
    fun clientHello(sni: String): ByteArray {
        fun u16(o: ByteArrayOutputStream, v: Int) { o.write(v shr 8 and 0xff); o.write(v and 0xff) }
        fun bytes(n: Int) = ByteArray(n).also { rnd.nextBytes(it) }
        fun ext(o: ByteArrayOutputStream, type: Int, body: ByteArray) { u16(o, type); u16(o, body.size); o.write(body) }
        fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

        val exts = ByteArrayOutputStream()
        val name = sni.toByteArray()
        if (name.isNotEmpty() && !sni.matches(Regex("[0-9.:]+"))) {
            val sn = ByteArrayOutputStream(); u16(sn, name.size + 3); sn.write(0); u16(sn, name.size); sn.write(name)
            ext(exts, 0, sn.toByteArray())
        }
        ext(exts, 10, b(0, 4, 0, 0x1d, 0, 0x17))
        ext(exts, 11, b(1, 0))
        ext(exts, 13, b(0, 16, 4, 3, 8, 4, 4, 1, 5, 3, 8, 5, 5, 1, 8, 6, 6, 1))
        ext(exts, 16, b(0, 12, 2, 'h'.code, '2'.code, 8) + "http/1.1".toByteArray())
        ext(exts, 43, b(4, 3, 4, 3, 3))
        ext(exts, 45, b(1, 1))
        val ks = ByteArrayOutputStream(); u16(ks, 36); u16(ks, 0x1d); u16(ks, 32); ks.write(bytes(32))
        ext(exts, 51, ks.toByteArray())

        val body = ByteArrayOutputStream()
        u16(body, 0x0303); body.write(bytes(32))
        body.write(32); body.write(bytes(32))
        val suites = intArrayOf(0x1301, 0x1302, 0x1303, 0xc02b, 0xc02f, 0xc02c, 0xc030, 0xcca9, 0xcca8)
        u16(body, suites.size * 2); suites.forEach { u16(body, it) }
        body.write(1); body.write(0)
        val e = exts.toByteArray(); u16(body, e.size); body.write(e)

        val hs = ByteArrayOutputStream()
        val bb = body.toByteArray()
        hs.write(1); hs.write(bb.size shr 16); hs.write(bb.size shr 8 and 0xff); hs.write(bb.size and 0xff); hs.write(bb)
        val h = hs.toByteArray()
        val rec = ByteArrayOutputStream()
        rec.write(0x16); u16(rec, 0x0301); u16(rec, h.size); rec.write(h)
        return rec.toByteArray()
    }
}

/** Where an address is: its country in Persian and its flag. */
object Geo {
    data class Place(val ip: String, val cc: String, val country: String) {
        val flag: String get() = if (cc.length == 2) cc.uppercase().map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("") else ""
    }

    private val cache = HashMap<String, Place>()

    /** [ip] empty = this device's own public address (through whatever tunnel is up). */
    suspend fun lookup(ip: String = "", proxy: java.net.Proxy? = null): Place? = withContext(Dispatchers.IO) {
        if (ip.isNotEmpty()) cache[ip]?.let { return@withContext it }
        // own address: the IPv4 one (the server picks IPv6 for a dual-stack site when it has it).
        // api.ipify.org answers only over IPv4; ipwho.is also has IPv6.
        // 0.2.0 (Android 0.4.9, issue #1 finding 7): HTTPS only; the plain-HTTP ip-api.com lookup is gone.
        val p = if (ip.isEmpty()) ipv4(proxy)?.let { v4 -> ipwho(v4, proxy) ?: Place(v4, "", "") } ?: ipwho("", proxy)
            else ipwho(ip, proxy)
        if (p != null && ip.isNotEmpty()) cache[ip] = p
        p
    }

    /** This device's public IPv4 address as seen through [proxy], or null. */
    private fun ipv4(proxy: java.net.Proxy?): String? =
        get("https://api.ipify.org?format=json", proxy)?.optString("ip")?.takeIf { it.matches(Regex("""\d+\.\d+\.\d+\.\d+""")) }

    /** The exit as seen through a local SOCKS port (the VPN tab: this app itself is outside its tunnel). */
    suspend fun viaSocks(port: Int): Place? =
        lookup("", java.net.Proxy(java.net.Proxy.Type.SOCKS, java.net.InetSocketAddress("127.0.0.1", port)))

    private fun get(url: String, proxy: java.net.Proxy?): JSONObject? = try {
        val c = (if (proxy != null) URL(url).openConnection(proxy) else URL(url).openConnection()) as HttpURLConnection
        c.connectTimeout = if (proxy != null) 8000 else 5000; c.readTimeout = if (proxy != null) 8000 else 5000; c.useCaches = false
        val t = c.inputStream.bufferedReader().readText(); c.disconnect(); JSONObject(t)
    } catch (_: Exception) {
        null
    }

    private fun fa(cc: String, fallback: String) =
        Locale("", cc).getDisplayCountry(Locale("fa")).takeIf { it.isNotBlank() && it != cc } ?: fallback

    private fun ipwho(ip: String, proxy: java.net.Proxy?): Place? {
        val j = get("https://ipwho.is/$ip", proxy) ?: return null
        if (!j.optBoolean("success", false)) return null
        val cc = j.optString("country_code")
        return Place(j.optString("ip"), cc, fa(cc, j.optString("country")))
    }
}
