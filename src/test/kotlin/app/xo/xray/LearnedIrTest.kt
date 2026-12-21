package app.xo.xray

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

/** Windows 0.1.2 = Android 0.4.4: learned Iranian sites (copy of app/src/test/.../LearnedIrTest.kt; [full] maps the Android call). */
class LearnedIrTest {
    private fun full(
        proxy: JSONObject, iranDirect: Boolean, socksPort: Int, geo: Boolean = true,
        overrides: XrayConfig.Overrides = XrayConfig.Overrides(), localDns: List<String> = XrayConfig.IR_FALLBACK_DNS,
        learned: List<String> = emptyList(), accessLog: String? = null,
    ): String = XrayConfig.full(proxy, XrayConfig.Options(iranDirect = iranDirect, socksPort = socksPort, geo = geo, overrides = overrides,
        localDns = localDns, learned = learned, accessLog = accessLog))

    private val ir = IpSet.parse(listOf("185.188.104.0/22", "185.143.232.0/22", "2.144.0.0/14"))
    private val remote = setOf("1.1.1.1", "8.8.8.8")
    private val iran = setOf("217.218.127.127")
    private fun ctx(ov: XrayConfig.Overrides = XrayConfig.Overrides()) = LearnedIr.Ctx(remote, iran, ir, ov)
    private val now = 1_800_000_000_000L
    private fun line(server: String, name: String, vararg ips: String) =
        "2026/12/04 12:47:38.383190 UDP:$server:53 got answer: $name. -> [${ips.joinToString(", ")}] 11.785055ms"
    private fun obs(list: List<LearnedSite>, vararg lines: String, ov: XrayConfig.Overrides = XrayConfig.Overrides(), at: Long = now) =
        LearnedIr.observe(list, lines.mapNotNull { LearnedIr.parse(it) }, ctx(ov), at)

    @Test fun parsesXrayDnsLogLines() {
        val a = LearnedIr.parse(line("1.1.1.1", "Digikala.com", "185.188.105.12", "185.188.104.12"))!!
        assertEquals("1.1.1.1", a.server); assertEquals("digikala.com", a.name)
        assertEquals(listOf("185.188.105.12", "185.188.104.12"), a.ips)
        val hit = LearnedIr.parse("2026/12/04 12:47:38.626233 UDP:1.1.1.1:53 cache HIT: example.com. -> [172.66.147.243, 104.20.23.154]")!!
        assertEquals("example.com", hit.name); assertEquals(2, hit.ips.size)
        assertEquals(emptyList<String>(), LearnedIr.parse("2026/12/04 12:47:38 UDP:1.1.1.1:53 got answer: nx.com. -> [] 12ms <rcode: 3>")!!.ips)
        assertNull(LearnedIr.parse("2026/12/04 12:47:38.371616 from 127.0.0.1:36092 accepted udp:1.1.1.1:53 [d -> dns-out]"))
    }

    @Test fun learnsOnlyWhenTheTunnelAnswerIsIranian() {
        // tunnel resolver says Iranian -> learned
        val l1 = obs(emptyList(), line("1.1.1.1", "www.digikala.com", "185.188.104.12", "185.188.107.12"))
        assertEquals(listOf("www.digikala.com"), l1.map { it.host })
        // foreign, mixed, or empty answers through the tunnel -> nothing
        assertTrue(obs(emptyList(), line("8.8.8.8", "www.paypal.com", "151.101.1.21")).isEmpty())
        assertTrue(obs(emptyList(), line("8.8.8.8", "mixed.example.com", "185.188.104.12", "151.101.1.21")).isEmpty())
        assertTrue(obs(emptyList(), line("8.8.8.8", "empty.example.com")).isEmpty())
        // an Iranian answer from the Iranian resolver (or any other server) never teaches a new name
        assertTrue(obs(emptyList(), line("217.218.127.127", "shop.example.com", "185.188.104.12")).isEmpty())
        assertTrue(obs(emptyList(), line("9.9.9.9", "shop.example.com", "185.188.104.12")).isEmpty())
        // the filtering page and private addresses are never "Iranian"
        assertTrue(obs(emptyList(), line("1.1.1.1", "blocked.example.com", "10.10.34.35")).isEmpty())
        // .ir is already asked locally; IPs and single labels are not names
        assertTrue(obs(emptyList(), line("1.1.1.1", "snapp.ir", "185.143.233.122")).isEmpty())
        assertNull(LearnedIr.candidate("185.188.104.12")); assertNull(LearnedIr.candidate("localhost")); assertNull(LearnedIr.candidate("printer.local"))
        // the exact hostname, not its parent domain
        assertEquals(listOf("cdn.shop.example.com"), obs(emptyList(), line("1.1.1.1", "cdn.shop.example.com", "2.144.1.1")).map { it.host })
    }

    @Test fun neverLearnsAlwaysVpnNames() {
        val ov = XrayConfig.Overrides.of("example.com\nfull:www.bank.com\nkeyword:paypal\nregexp:^sec\\.", "")
        assertTrue(obs(emptyList(), line("1.1.1.1", "shop.example.com", "185.188.104.12"), ov = ov).isEmpty())
        assertTrue(obs(emptyList(), line("1.1.1.1", "www.bank.com", "185.188.104.12"), ov = ov).isEmpty())
        assertTrue(obs(emptyList(), line("1.1.1.1", "my-paypal.com", "185.188.104.12"), ov = ov).isEmpty())
        assertTrue(obs(emptyList(), line("1.1.1.1", "sec.foo.com", "185.188.104.12"), ov = ov).isEmpty())
        assertEquals(1, obs(emptyList(), line("1.1.1.1", "bank.com", "185.188.104.12"), ov = ov).size) // full: is exact
        // a name learned before it was put in "always VPN" is dropped
        val old = listOf(LearnedSite("shop.example.com", now - 1000, now - 1000))
        assertTrue(obs(old, line("217.218.127.127", "shop.example.com", "185.188.104.12"), ov = ov).isEmpty())
        assertEquals(emptyList<String>(), LearnedIr.forConfig(old, now, ov))
    }

    @Test fun dropsWhenIranOrTheTunnelSaysOtherwise() {
        val l = listOf(LearnedSite("www.shop.com", now - 120_000, now - 120_000))
        // the Iranian resolver: Iranian answer keeps it (and marks it used)
        val kept = obs(l, line("217.218.127.127", "www.shop.com", "185.188.104.12"))
        assertEquals(1, kept.size); assertEquals(now, kept[0].usedAt); assertEquals(now - 120_000, kept[0].learnedAt)
        // filtering page or a foreign address from the Iranian resolver -> forgotten
        assertTrue(obs(l, line("217.218.127.127", "www.shop.com", "10.10.34.36")).isEmpty())
        assertTrue(obs(l, line("217.218.127.127", "www.shop.com", "104.20.23.154")).isEmpty())
        // the tunnel answering it with a foreign address (Iranian answer was dropped) -> forgotten
        assertTrue(obs(l, line("1.1.1.1", "www.shop.com", "104.20.23.154")).isEmpty())
        // nothing relevant: the very same list comes back (no save)
        assertSame(l, obs(l, line("1.1.1.1", "other.com", "104.20.23.154")))
    }

    @Test fun expiresAfter30DaysAndKeepsTheMostRecentlyUsed() {
        val day = 24 * 3600 * 1000L
        val list = listOf(LearnedSite("old.com", now - 31 * day, now), LearnedSite("new.com", now - 29 * day, now - day))
        assertEquals(listOf("new.com"), LearnedIr.prune(list, now).map { it.host })
        assertEquals(listOf("new.com"), LearnedIr.forConfig(list, now, XrayConfig.Overrides()))
        val many = (0 until 10).map { LearnedSite("s$it.com", now - 1000, now - it * 1000L) }
        assertEquals((0 until 4).map { "s$it.com" }, LearnedIr.prune(many, now, max = 4).map { it.host })
        // the cap holds while learning: 2000 + 1 new -> 2000, the least recently used goes
        val full = (0 until LearnedIr.MAX).map { LearnedSite("h$it.example.com", now - 1000, now - 1000 - it) }
        val after = obs(full, line("1.1.1.1", "fresh.example.com", "185.188.104.12"))
        assertEquals(LearnedIr.MAX, after.size)
        assertTrue(after.any { it.host == "fresh.example.com" })
        assertFalse(after.any { it.host == "h${LearnedIr.MAX - 1}.example.com" })
    }

    private fun servers(cfg: String) = JSONObject(cfg).getJSONObject("dns").getJSONArray("servers")
    private fun proxy() = XrayConfig.outbound("trojan://pw@203.0.113.5:443?sni=a.example.com#t")

    @Test fun configPutsLearnedNamesUnderTheIranianResolverOnly() {
        val ov = XrayConfig.Overrides.of("vpn.example.com", "")
        val cfg = full(proxy(), iranDirect = true, socksPort = 10808, overrides = ov, localDns = listOf("217.218.127.127"),
            learned = listOf("www.digikala.com", "x.vpn.example.com", "snapp.ir", "WWW.DIGIKALA.COM"), accessLog = "/tmp/x.log")
        val s = servers(cfg)
        var irServers = 0
        for (i in 0 until s.length()) {
            val o = s.optJSONObject(i) ?: continue
            val d = (0 until o.getJSONArray("domains").length()).map { o.getJSONArray("domains").getString(it) }
            if (o.optString("tag") == XrayConfig.DNS_TAG_IR) {
                irServers++
                assertTrue(d.contains("full:www.digikala.com"))
                assertEquals(1, d.count { it == "full:www.digikala.com" })
                assertFalse(d.any { it.contains("vpn.example.com") }) // "always VPN" wins
                assertFalse(d.contains("full:snapp.ir"))
            } else assertFalse(d.any { it.startsWith("full:www.digikala") }) // never under the tunnel's resolver list
        }
        assertEquals(1, irServers)
        // plain remote resolvers stay last and untouched
        assertEquals("1.1.1.1", s.getString(s.length() - 2)); assertEquals("8.8.8.8", s.getString(s.length() - 1))
        // never in routing: routing stays by IP
        assertFalse(JSONObject(cfg).getJSONObject("routing").toString().contains("digikala"))
        val log = JSONObject(cfg).getJSONObject("log")
        assertEquals("/tmp/x.log", log.getString("access")); assertTrue(log.getBoolean("dnsLog"))
        // Iranian sites off, or no geo files: learned names are not used at all
        assertFalse(full(proxy(), iranDirect = false, socksPort = 1, learned = listOf("www.digikala.com")).contains("digikala"))
        assertFalse(full(proxy(), iranDirect = true, socksPort = 1, geo = false, learned = listOf("www.digikala.com")).contains("digikala"))
        // without learning there is no access log
        assertEquals("none", JSONObject(full(proxy(), true, 1)).getJSONObject("log").getString("access"))
        assertFalse(JSONObject(full(proxy(), true, 1)).getJSONObject("log").has("dnsLog"))
    }

    @Test fun readsCountryRangesFromGeoipDat() {
        // a tiny geoip.dat: US 1.0.0.0/24, IR 2.144.0.0/14 + 5.0.0.0/24 (+ an IPv6 range)
        fun vi(o: ByteArrayOutputStream, v: Int) { var x = v; while (x >= 0x80) { o.write(x and 0x7f or 0x80); x = x ushr 7 }; o.write(x) }
        fun ld(o: ByteArrayOutputStream, tag: Int, b: ByteArray) { vi(o, tag); vi(o, b.size); o.write(b) }
        fun cidr(ip: ByteArray, p: Int) = ByteArrayOutputStream().also { ld(it, 0x0A, ip); vi(it, 0x10); vi(it, p) }.toByteArray()
        fun geo(cc: String, vararg c: ByteArray) = ByteArrayOutputStream().also { o -> ld(o, 0x0A, cc.toByteArray()); c.forEach { ld(o, 0x12, it) } }.toByteArray()
        val file = ByteArrayOutputStream()
        ld(file, 0x0A, geo("US", cidr(byteArrayOf(1, 0, 0, 0), 24)))
        ld(file, 0x0A, geo("IR", cidr(byteArrayOf(2, 144.toByte(), 0, 0), 14), cidr(byteArrayOf(5, 0, 0, 0), 24), cidr(ByteArray(16) { 0x20 }, 32)))
        val set = GeoIp.read(ByteArrayInputStream(file.toByteArray()), "ir")!!
        assertTrue(set.contains("2.147.255.255")); assertTrue(set.contains("5.0.0.9"))
        assertFalse(set.contains("2.148.0.0")); assertFalse(set.contains("1.0.0.1")); assertFalse(set.contains("nope"))
        assertNull(GeoIp.read(ByteArrayInputStream(file.toByteArray()), "DE"))
        // the real file Xray routes with, when it is here
        val real = File("/workspace/work/xray-linux/geoip.dat")
        if (real.exists()) {
            val r = GeoIp.load(real)!!
            assertTrue(r.contains("185.188.104.12")); assertTrue(r.contains("185.143.233.122"))
            assertFalse(r.contains("1.1.1.1")); assertFalse(r.contains("10.10.34.35"))
        }
    }

    /** Writes sample configs for `xray run -test` when X1_DUMP names a directory. */
    @Test fun dumpConfigsForXrayTest() {
        val dir = System.getenv("X1_DUMP")?.let { File(it) }?.takeIf { it.isDirectory } ?: return
        val learned = listOf("www.digikala.com", "cdn.example-shop.com", "x.vpn.example.com")
        val ov = XrayConfig.Overrides.of("vpn.example.com\ngeosite:google\n203.0.113.0/24", "direct.example.com")
        File(dir, "learned.json").writeText(full(proxy(), true, 10808, overrides = ov, localDns = listOf("217.218.127.127", "217.218.155.155"),
            learned = learned, accessLog = File(dir, "access.log").absolutePath))
        File(dir, "learned-many.json").writeText(full(proxy(), true, 10808,
            learned = (0 until LearnedIr.MAX).map { "h$it.example.com" }, accessLog = File(dir, "access2.log").absolutePath))
        File(dir, "learned-off.json").writeText(full(proxy(), false, 10808, learned = learned))
    }
}
