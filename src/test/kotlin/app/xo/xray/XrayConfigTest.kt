package app.xo.xray

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.Base64

class XrayConfigTest {
    private fun b64(s: String) = Base64.getEncoder().encodeToString(s.toByteArray())
    private fun JSONArray.strs() = (0 until length()).map { getString(it) }
    private fun vnext(o: JSONObject) = o.getJSONObject("settings").getJSONArray("vnext").getJSONObject(0)
    private fun user(o: JSONObject) = vnext(o).getJSONArray("users").getJSONObject(0)

    @Test fun vlessRealityVision() {
        val o = XrayConfig.outbound(
            "vless://11111111-2222-3333-4444-555555555555@203.0.113.5:443?encryption=none&flow=xtls-rprx-vision&security=reality" +
                "&sni=www.speedtest.net&fp=chrome&pbk=PUBKEYabc&sid=6ba85179e30d4fc2&spx=%2Fhello&type=tcp&headerType=none#r1"
        )
        assertEquals("vless", o.getString("protocol"))
        assertEquals("proxy", o.getString("tag"))
        assertEquals("203.0.113.5", vnext(o).getString("address"))
        assertEquals(443, vnext(o).getInt("port"))
        assertEquals("11111111-2222-3333-4444-555555555555", user(o).getString("id"))
        assertEquals("xtls-rprx-vision", user(o).getString("flow"))
        assertEquals("none", user(o).getString("encryption"))
        val s = o.getJSONObject("streamSettings")
        assertEquals("raw", s.getString("network"))
        assertEquals("reality", s.getString("security"))
        val r = s.getJSONObject("realitySettings")
        assertEquals("www.speedtest.net", r.getString("serverName"))
        assertEquals("chrome", r.getString("fingerprint"))
        assertEquals("PUBKEYabc", r.getString("publicKey"))
        assertEquals("6ba85179e30d4fc2", r.getString("shortId"))
        assertEquals("/hello", r.getString("spiderX"))
        assertFalse(s.has("tlsSettings"))
    }

    @Test fun vlessWsTlsHostIsSni() {
        val o = XrayConfig.outbound("vless://uuid-1@1.2.3.4:2053?security=tls&type=ws&host=cdn.example.com&path=%2Fws%3Fed%3D2048&alpn=h2%2Chttp%2F1.1&fp=firefox#w")
        val s = o.getJSONObject("streamSettings")
        assertEquals("ws", s.getString("network"))
        assertEquals("/ws?ed=2048", s.getJSONObject("wsSettings").getString("path"))
        assertEquals("cdn.example.com", s.getJSONObject("wsSettings").getString("host"))
        val t = s.getJSONObject("tlsSettings")
        assertEquals("tls", s.getString("security"))
        assertEquals("cdn.example.com", t.getString("serverName"))
        assertEquals(listOf("h2", "http/1.1"), t.getJSONArray("alpn").strs())
        assertEquals("firefox", t.getString("fingerprint"))
        assertFalse(t.has("allowInsecure")) // removed from Xray-core: would fail the whole config
        assertFalse(user(o).has("flow"))
    }

    @Test fun vlessGrpcAndXhttpAndHttpUpgrade() {
        val g = XrayConfig.outbound("vless://u@h.example.com:443?security=reality&pbk=K&type=grpc&serviceName=gsvc&mode=multi&authority=a.example.com")
            .getJSONObject("streamSettings")
        assertEquals("grpc", g.getString("network"))
        assertEquals("gsvc", g.getJSONObject("grpcSettings").getString("serviceName"))
        assertTrue(g.getJSONObject("grpcSettings").getBoolean("multiMode"))
        assertEquals("a.example.com", g.getJSONObject("grpcSettings").getString("authority"))
        assertEquals("a.example.com", g.getJSONObject("realitySettings").getString("serverName"))

        val x = XrayConfig.outbound(
            "vless://u@h.example.com:443?security=tls&sni=s.example.com&type=xhttp&path=%2Fx&host=x.example.com&mode=packet-up" +
                "&extra=%7B%22xPaddingBytes%22%3A%22100-1000%22%7D"
        ).getJSONObject("streamSettings")
        assertEquals("xhttp", x.getString("network"))
        val xs = x.getJSONObject("xhttpSettings")
        assertEquals("/x", xs.getString("path")); assertEquals("x.example.com", xs.getString("host")); assertEquals("packet-up", xs.getString("mode"))
        assertEquals("100-1000", xs.getJSONObject("extra").getString("xPaddingBytes"))
        assertEquals("s.example.com", x.getJSONObject("tlsSettings").getString("serverName"))

        val hu = XrayConfig.outbound("vless://u@1.2.3.4:443?type=httpupgrade&security=tls&host=hu.example.com&path=%2Fup")
            .getJSONObject("streamSettings")
        assertEquals("httpupgrade", hu.getString("network"))
        assertEquals("/up", hu.getJSONObject("httpupgradeSettings").getString("path"))
        assertEquals("hu.example.com", hu.getJSONObject("tlsSettings").getString("serverName"))
    }

    @Test fun tcpHttpHeader() {
        val s = XrayConfig.outbound("vless://u@10.1.2.3:80?type=tcp&headerType=http&host=a.com%2Cb.com&path=%2Fp")
            .getJSONObject("streamSettings")
        val h = s.getJSONObject("rawSettings").getJSONObject("header")
        assertEquals("http", h.getString("type"))
        assertEquals(listOf("a.com", "b.com"), h.getJSONObject("request").getJSONObject("headers").getJSONArray("Host").strs())
        assertEquals(listOf("/p"), h.getJSONObject("request").getJSONArray("path").strs())
    }

    @Test fun kcpGoesToFinalmask() {
        val s = XrayConfig.outbound("vless://u@192.168.1.10:4000?type=kcp&headerType=wechat-video&seed=SEED")
            .getJSONObject("streamSettings")
        assertEquals("kcp", s.getString("network"))
        val masks = s.getJSONObject("finalmask").getJSONArray("udp")
        assertEquals(2, masks.length())
        assertEquals("mkcp-legacy", masks.getJSONObject(0).getString("type"))
        assertEquals("SEED", masks.getJSONObject(0).getJSONObject("settings").getString("value"))
        assertEquals("wechat", masks.getJSONObject(1).getJSONObject("settings").getString("header"))
        assertFalse(s.getJSONObject("kcpSettings").has("seed"))
    }

    @Test fun realityNeedsKeyAndSupportedTransport() {
        try { XrayConfig.outbound("vless://u@1.2.3.4:443?security=reality&type=tcp"); fail() } catch (_: UnsupportedLink) {}
        try { XrayConfig.outbound("vless://u@1.2.3.4:443?security=reality&pbk=K&type=ws"); fail() } catch (_: UnsupportedLink) {}
        try { XrayConfig.outbound("vless://u@1.2.3.4:443?type=h2"); fail() } catch (_: UnsupportedLink) {}
    }

    @Test fun plainVlessTrojanToPublicServerRefused() {
        // Xray-core 26.x refuses these configs at load time; say so before connecting
        assertTrue(XrayConfig.problem("vless://u@203.0.113.5:443?encryption=none&security=none&type=tcp")!!.contains("TLS"))
        assertTrue(XrayConfig.problem("vless://u@v.example.com:80?type=ws&security=none") != null)
        assertTrue(XrayConfig.problem("trojan://p@203.0.113.5:80?security=none") != null)
        assertNull(XrayConfig.problem("vless://u@10.0.0.2:80?type=tcp"))
        assertNull(XrayConfig.problem("vless://u@203.0.113.5:80?encryption=mlkem768x25519plus.native.0rtt.abc&type=tcp"))
        assertNull(XrayConfig.problem("vmess://" + b64("""{"add":"203.0.113.5","port":"80","id":"x","net":"tcp"}""")))
        assertFalse(XrayConfig.isPublic("fd00::1")); assertTrue(XrayConfig.isPublic("8.8.8.8")); assertFalse(XrayConfig.isPublic("router.lan"))
    }

    @Test fun trojanDefaultsToTls() {
        val o = XrayConfig.outbound("trojan://p%40ss@t.example.com:443?type=grpc&serviceName=tg#t")
        assertEquals("trojan", o.getString("protocol"))
        val sv = o.getJSONObject("settings").getJSONArray("servers").getJSONObject(0)
        assertEquals("p@ss", sv.getString("password"))
        assertEquals("t.example.com", sv.getString("address"))
        val s = o.getJSONObject("streamSettings")
        assertEquals("tls", s.getString("security"))
        assertEquals("t.example.com", s.getJSONObject("tlsSettings").getString("serverName"))
        assertEquals("tg", s.getJSONObject("grpcSettings").getString("serviceName"))
    }

    @Test fun vmessWsTls() {
        val j = """{"v":"2","ps":"vm","add":"1.2.3.4","port":"8443","id":"aaaa-bbbb","aid":"0","scy":"auto","net":"ws","type":"none","host":"v.example.com","path":"/vm","tls":"tls","sni":"","alpn":"http/1.1","fp":"chrome"}"""
        val o = XrayConfig.outbound("vmess://" + b64(j))
        assertEquals("vmess", o.getString("protocol"))
        assertEquals(8443, vnext(o).getInt("port"))
        assertEquals("aaaa-bbbb", user(o).getString("id"))
        assertEquals("auto", user(o).getString("security"))
        val s = o.getJSONObject("streamSettings")
        assertEquals("ws", s.getString("network"))
        assertEquals("/vm", s.getJSONObject("wsSettings").getString("path"))
        assertEquals("v.example.com", s.getJSONObject("tlsSettings").getString("serverName"))
        assertEquals("chrome", s.getJSONObject("tlsSettings").getString("fingerprint"))
    }

    @Test fun vmessGrpcAndPlainTcp() {
        val g = XrayConfig.outbound("vmess://" + b64("""{"add":"h.com","port":443,"id":"x","net":"grpc","path":"svc","type":"multi","tls":"tls"}"""))
            .getJSONObject("streamSettings")
        assertEquals("svc", g.getJSONObject("grpcSettings").getString("serviceName"))
        assertTrue(g.getJSONObject("grpcSettings").getBoolean("multiMode"))
        val t = XrayConfig.outbound("vmess://" + b64("""{"add":"1.1.1.1","port":"80","id":"x","net":"tcp","tls":""}"""))
            .getJSONObject("streamSettings")
        assertEquals("raw", t.getString("network"))
        assertFalse(t.has("security"))
    }

    @Test fun shadowsocksForms() {
        // SIP002 with base64 userinfo
        val a = XrayConfig.outbound("ss://" + b64("chacha20-ietf-poly1305:pw1") + "@5.6.7.8:8388#s1")
        val sa = a.getJSONObject("settings").getJSONArray("servers").getJSONObject(0)
        assertEquals("shadowsocks", a.getString("protocol"))
        assertEquals("chacha20-ietf-poly1305", sa.getString("method")); assertEquals("pw1", sa.getString("password"))
        assertEquals("5.6.7.8", sa.getString("address")); assertEquals(8388, sa.getInt("port"))
        // whole thing base64 (legacy)
        val b = XrayConfig.outbound("ss://" + b64("aes-256-gcm:pw:2@9.9.9.9:443") + "#s2")
        val sb = b.getJSONObject("settings").getJSONArray("servers").getJSONObject(0)
        assertEquals("aes-256-gcm", sb.getString("method")); assertEquals("pw:2", sb.getString("password")); assertEquals("9.9.9.9", sb.getString("address"))
        // plain 2022 key
        val c = XrayConfig.outbound("ss://2022-blake3-aes-128-gcm:a2V5a2V5a2V5a2V5a2V5a2V5@[2001:db8::1]:443")
        val sc = c.getJSONObject("settings").getJSONArray("servers").getJSONObject(0)
        assertEquals("2001:db8::1", sc.getString("address"))
        try { XrayConfig.outbound("ss://" + b64("aes-256-gcm:pw") + "@1.1.1.1:443/?plugin=v2ray-plugin%3Bmode%3Dwebsocket"); fail() } catch (_: UnsupportedLink) {}
    }

    @Test fun hysteria2() {
        val o = XrayConfig.outbound("hysteria2://secret@hy.example.com:8443?sni=s.example.com&obfs=salamander&obfs-password=ob#h")
        assertEquals("hysteria", o.getString("protocol"))
        assertEquals(2, o.getJSONObject("settings").getInt("version"))
        val s = o.getJSONObject("streamSettings")
        assertEquals("hysteria", s.getString("network"))
        assertEquals("secret", s.getJSONObject("hysteriaSettings").getString("auth"))
        assertEquals("s.example.com", s.getJSONObject("tlsSettings").getString("serverName"))
        assertEquals(listOf("h3"), s.getJSONObject("tlsSettings").getJSONArray("alpn").strs())
        assertEquals("salamander", s.getJSONObject("finalmask").getJSONArray("udp").getJSONObject(0).getString("type"))
    }


    @Test fun threeXuiXhttpAndHysteria2Links() {
        // Shapes 3x-ui generates: xhttp with extra={"mode":"auto"}, hy2 with alpn/fp/security params.
        val x = XrayConfig.outbound(
            "vless://u@h.example.com:54894?alpn=h2%2Chttp%2F1.1&encryption=none&extra=%7B%22mode%22%3A%22auto%22%7D" +
                "&fp=chrome&host=h.example.com&mode=auto&path=%2Fx&security=tls&sni=h.example.com&type=xhttp#x"
        ).getJSONObject("streamSettings")
        assertEquals("xhttp", x.getString("network"))
        assertEquals("auto", x.getJSONObject("xhttpSettings").getString("mode"))
        assertFalse(x.getJSONObject("xhttpSettings").has("extra"))
        val h = XrayConfig.outbound("hysteria2://secret@h.example.com:32536?alpn=h3&fp=chrome&security=tls&sni=h.example.com#h")
        assertEquals("hysteria", h.getString("protocol"))
        assertEquals(32536, h.getJSONObject("settings").getInt("port"))
    }

    @Test fun unsupported() {
        assertFalse(XrayConfig.supported("tuic://u:p@1.2.3.4:443"))
        assertTrue(XrayConfig.supported("hy2://p@1.2.3.4:443"))
        try { XrayConfig.outbound("tuic://u:p@1.2.3.4:443"); fail() } catch (_: UnsupportedLink) {}
        try { XrayConfig.outbound("vless://@1.2.3.4:443"); fail() } catch (_: UnsupportedLink) {}
    }

    /** The Android test's call, on the Windows Options. */
    private fun full(
        proxy: JSONObject, iranDirect: Boolean, socksPort: Int, geo: Boolean = true,
        overrides: XrayConfig.Overrides = XrayConfig.Overrides(), localDns: List<String> = XrayConfig.IR_FALLBACK_DNS,
    ): String = XrayConfig.full(proxy, XrayConfig.Options(iranDirect = iranDirect, socksPort = socksPort, geo = geo, overrides = overrides, localDns = localDns))

    private fun rules(cfg: JSONObject) = cfg.getJSONObject("routing").getJSONArray("rules").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    private fun outs(cfg: JSONObject) = cfg.getJSONArray("outbounds").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
    private fun dnsServers(cfg: JSONObject) = cfg.getJSONObject("dns").getJSONArray("servers").let { a -> (0 until a.length()).map { a.get(it) } }
    private fun ruleIndex(r: List<JSONObject>, key: String, value: String) =
        r.indexOfFirst { it.has(key) && it.getJSONArray(key).strs().contains(value) }

    @Test fun fullConfigIranDirect() {
        val out = XrayConfig.outbound("vless://u@1.2.3.4:443?security=tls&sni=a.com")
        val cfg = JSONObject(full(out, iranDirect = true, socksPort = 10999))
        val inb = cfg.getJSONArray("inbounds")
        assertEquals("tun", inb.getJSONObject(0).getString("protocol"))
        assertEquals("127.0.0.1", inb.getJSONObject(1).getString("listen"))
        assertEquals(10999, inb.getJSONObject(1).getInt("port"))
        // proxy is the first outbound = the default for anything no rule takes
        assertEquals("proxy", outs(cfg)[0].getString("tag"))
        val r = rules(cfg)
        assertEquals("dns-out", r[0].getString("outboundTag"))
        assertEquals("53", r[0].getString("port"))
        val ip = r.first { it.has("ip") && it.getJSONArray("ip").strs().contains("geoip:ir") }
        assertEquals(listOf("geoip:ir", "geoip:private"), ip.getJSONArray("ip").strs())
        assertEquals("direct", ip.getString("outboundTag"))
        assertEquals("IPIfNonMatch", cfg.getJSONObject("routing").getString("domainStrategy"))
    }

    @Test fun iranianTrafficIsRoutedByIpNotByDomain() {
        val out = XrayConfig.outbound("vless://u@1.2.3.4:443?security=tls&sni=a.com")
        for (geo in listOf(true, false)) {
            val cfg = JSONObject(full(out, iranDirect = true, socksPort = 10999, geo = geo))
            val r = rules(cfg)
            // no routing rule looks at domain names at all (no .ir, geosite:ir, category-ir, regexp)
            assertNull(r.firstOrNull { it.has("domain") })
            val routing = cfg.getJSONObject("routing").toString()
            for (bad in listOf("domain:ir", "geosite:", "category-ir", "regexp:", "\\\\.ir")) assertFalse(bad, routing.contains(bad))
            // no catch-all rule: with IPIfNonMatch it would match before any domain gets resolved for geoip
            assertNull(r.firstOrNull { it.has("network") })
            assertTrue(r.all { it.has("inboundTag") || it.has("ip") || it.has("domain") })
            assertEquals("direct", r.last().getString("outboundTag"))
        }
    }

    @Test fun dnsIranianNamesLocalForeignThroughTunnel() {
        val out = XrayConfig.outbound("vless://u@1.2.3.4:443?security=tls&sni=a.com")
        val cfg = JSONObject(full(out, iranDirect = true, socksPort = 10999, localDns = listOf("192.168.1.1")))
        val dns = cfg.getJSONObject("dns")
        assertEquals("dns-remote", dns.getString("tag"))
        assertEquals("UseIPv4", dns.getString("queryStrategy"))
        val sv = dnsServers(cfg)
        val ir = sv.filterIsInstance<JSONObject>().single()
        assertEquals("192.168.1.1", ir.getString("address"))
        assertEquals("dns-ir", ir.getString("tag"))
        assertTrue(ir.getBoolean("skipFallback")) // foreign names never fall back to the Iranian resolver
        assertEquals(listOf("domain:ir", "geosite:category-ir"), ir.getJSONArray("domains").strs())
        assertEquals(listOf("10.10.34.0/24", "198.18.0.0/15"), ir.getJSONArray("unexpectedIPs").strs())
        assertEquals(listOf("1.1.1.1", "8.8.8.8"), sv.filterIsInstance<String>())
        val r = rules(cfg)
        val remote = r.first { it.has("inboundTag") && it.getJSONArray("inboundTag").strs() == listOf("dns-remote") }
        assertEquals("proxy", remote.getString("outboundTag"))
        val local = r.first { it.has("inboundTag") && it.getJSONArray("inboundTag").strs() == listOf("dns-ir") }
        assertEquals("direct", local.getString("outboundTag"))
        // the remote-DNS rule comes before anything the user can send direct
        assertTrue(r.indexOf(remote) < r.indexOfFirst { it.has("ip") })
        // direct connections resolve through Xray's DNS (so .ir via the Iranian resolver)
        assertEquals("UseIPv4", outs(cfg).first { it.getString("tag") == "direct" }.getJSONObject("streamSettings").getJSONObject("sockopt").getString("domainStrategy"))
        // without geo files only .ir names go to the local resolver
        val nogeo = JSONObject(full(out, iranDirect = true, socksPort = 10999, geo = false))
        val irNoGeo = dnsServers(nogeo).filterIsInstance<JSONObject>()
        assertEquals(XrayConfig.IR_FALLBACK_DNS, irNoGeo.map { it.getString("address") })
        assertTrue(irNoGeo.all { it.getJSONArray("domains").strs() == listOf("domain:ir") })
    }

    @Test fun localDnsPicksIranianResolvers() {
        // Windows: the network's own resolvers (at most 2), then always TCI's, so a fake-IP or dead one has a backup
        assertEquals(listOf("192.168.1.1", "5.200.200.200") + XrayConfig.IR_FALLBACK_DNS, XrayConfig.localDns(listOf("192.168.1.1", "5.200.200.200", "5.200.200.201")))
        assertEquals(XrayConfig.IR_FALLBACK_DNS, XrayConfig.localDns(listOf("8.8.8.8", "1.1.1.1")))
        assertEquals(XrayConfig.IR_FALLBACK_DNS, XrayConfig.localDns(emptyList()))
        // X1's own TUN DNS and loopback never; a tethering TUN's virtual resolver is kept (its fake answers are dropped)
        assertEquals(listOf("10.0.0.1") + XrayConfig.IR_FALLBACK_DNS, XrayConfig.localDns(listOf("172.19.0.2", "127.0.0.1", "10.0.0.1", "fe80::1")))
        // the fallback is not listed twice
        assertEquals(listOf("217.218.155.155", "217.218.127.127"), XrayConfig.localDns(listOf("217.218.155.155")))
    }

    @Test fun overridesOrderAlwaysVpnWins() {
        val out = XrayConfig.outbound("vless://u@1.2.3.4:443?security=tls&sni=a.com")
        val ov = XrayConfig.Overrides.of(
            alwaysVpn = "panel.example.ir\nhttps://shop.example.ir/login\n5.160.0.0/16\n# comment\n",
            alwaysDirect = "*.bank.com\n203.0.113.7\nnot a domain!",
        )
        assertEquals(listOf("not a domain!"), ov.alwaysDirect.bad)
        val cfg = JSONObject(full(out, iranDirect = true, socksPort = 10999, overrides = ov))
        val r = rules(cfg)
        val vpnDom = ruleIndex(r, "domain", "domain:panel.example.ir")
        val vpnIp = ruleIndex(r, "ip", "5.160.0.0/16")
        val dirDom = ruleIndex(r, "domain", "domain:bank.com")
        val dirIp = ruleIndex(r, "ip", "203.0.113.7")
        val geoIr = ruleIndex(r, "ip", "geoip:ir")
        assertEquals(listOf("domain:panel.example.ir", "domain:shop.example.ir"), r[vpnDom].getJSONArray("domain").strs())
        assertEquals("proxy", r[vpnDom].getString("outboundTag")); assertEquals("proxy", r[vpnIp].getString("outboundTag"))
        assertEquals("direct", r[dirDom].getString("outboundTag")); assertEquals("direct", r[dirIp].getString("outboundTag"))
        // always-VPN before always-direct before geoip:ir
        assertTrue(vpnDom < dirDom && vpnIp < dirDom && dirDom < geoIr && dirIp < geoIr && vpnIp < geoIr)
        // DNS: always-VPN names through the tunnel first, always-direct names via the Iranian resolver
        val sv = dnsServers(cfg).filterIsInstance<JSONObject>()
        assertEquals("1.1.1.1", sv[0].getString("address"))
        assertFalse(sv[0].has("tag")) // inherits dns-remote -> proxy
        assertTrue(sv[0].getJSONArray("domains").strs().contains("domain:panel.example.ir"))
        assertTrue(sv.drop(1).all { it.getString("tag") == "dns-ir" && it.getJSONArray("domains").strs().contains("domain:bank.com") })
    }

    @Test fun overridesWithIranDirectOff() {
        val out = XrayConfig.outbound("trojan://p@1.2.3.4:443")
        val plain = JSONObject(full(out, iranDirect = false, socksPort = 10808))
        assertEquals("AsIs", plain.getJSONObject("routing").getString("domainStrategy"))
        assertTrue(dnsServers(plain).all { it is String }) // nothing asked outside the tunnel
        val ov = XrayConfig.Overrides.of("", "local.example.com\n198.51.100.0/24")
        val cfg = JSONObject(full(out, iranDirect = false, socksPort = 10808, overrides = ov))
        val r = rules(cfg)
        assertEquals("IPIfNonMatch", cfg.getJSONObject("routing").getString("domainStrategy"))
        assertEquals("direct", r[ruleIndex(r, "domain", "domain:local.example.com")].getString("outboundTag"))
        assertEquals("direct", r[ruleIndex(r, "ip", "198.51.100.0/24")].getString("outboundTag"))
        assertFalse(cfg.toString().contains("geoip:ir"))
        val ir = dnsServers(cfg).filterIsInstance<JSONObject>()
        assertTrue(ir.isNotEmpty() && ir.all { it.getJSONArray("domains").strs() == listOf("domain:local.example.com") })
    }

    @Test fun parseUserList() {
        val l = XrayConfig.parseList(
            "Panel.Example.IR\n.cdn.example.com\nhttp://a.example.org:8080/x?y=1\n1.2.3.4\n10.0.0.0/8\n2001:db8::/32\n" +
                "geoip:cloudflare\nfull:exact.example.com\nkeyword:tracker\nregexp:^ads\\d+\\.\nایران.ir\n1.2.3.4/40\n-bad.com\n\n  # just a comment"
        )
        assertEquals(
            listOf("domain:panel.example.ir", "domain:cdn.example.com", "domain:a.example.org", "full:exact.example.com",
                "keyword:tracker", "regexp:^ads\\d+\\.", "domain:xn--mgba3a4f16a.ir"), l.domains
        )
        assertEquals(listOf("1.2.3.4", "10.0.0.0/8", "2001:db8::/32", "geoip:cloudflare"), l.ips)
        assertEquals(listOf("1.2.3.4/40", "-bad.com"), l.bad)
        assertTrue(XrayConfig.parseList("  \n# x\n").isEmpty)
    }

    @Test fun fullConfigEverythingProxied() {
        val out = XrayConfig.outbound("trojan://p@1.2.3.4:443")
        val cfg = JSONObject(full(out, iranDirect = false, socksPort = 10808))
        val r = rules(cfg)
        assertNull(r.firstOrNull { it.has("domain") })
        val ip = r.first { it.has("ip") }
        assertEquals(listOf("geoip:private"), ip.getJSONArray("ip").strs())
        assertFalse(cfg.toString().contains("geoip:ir"))
        assertFalse(cfg.toString().contains("category-ir"))
    }

    @Test fun fullConfigWithoutGeoFiles() {
        val out = XrayConfig.outbound("vless://u@1.2.3.4:443?security=tls&sni=a.com")
        val ov = XrayConfig.Overrides.of("geoip:cloudflare\ngeosite:google\nvpn.example.com", "1.2.3.4")
        for (iran in listOf(true, false)) {
            val text = full(out, iranDirect = iran, socksPort = 10999, geo = false, overrides = ov)
            // nothing that makes Xray open geoip.dat or geosite.dat
            assertFalse(text.contains("geosite:"))
            assertFalse(text.contains("geoip:"))
            val r = rules(JSONObject(text))
            val ip = r.last()
            assertEquals("direct", ip.getString("outboundTag"))
            assertTrue(ip.getJSONArray("ip").strs().containsAll(listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "127.0.0.0/8", "fc00::/7")))
            assertEquals("proxy", r[ruleIndex(r, "domain", "domain:vpn.example.com")].getString("outboundTag"))
            assertEquals("direct", r[ruleIndex(r, "ip", "1.2.3.4")].getString("outboundTag"))
        }
        assertTrue(XrayConfig.isGeoError("common/geodata: failed to open geosite.dat > stat C:\\Program Files\\X1\\app\\resources\\geosite.dat: no such file or directory"))
        assertFalse(XrayConfig.isGeoError("dial tcp: i/o timeout"))
    }

    @Test fun delayConfigIsSocksAndTheOutbound() {
        val out = XrayConfig.outbound("vless://u@1.2.3.4:443?security=tls&sni=a.com")
        val cfg = JSONObject(XrayConfig.forDelay(out, 23456))
        val inb = cfg.getJSONArray("inbounds")
        assertEquals(1, inb.length())
        assertEquals("socks", inb.getJSONObject(0).getString("protocol"))
        assertEquals("127.0.0.1", inb.getJSONObject(0).getString("listen"))
        assertEquals(23456, inb.getJSONObject(0).getInt("port"))
        assertFalse(cfg.has("routing")) // first outbound = proxy, and no geo files needed
        assertFalse(cfg.toString().contains("geoip"))
        assertEquals("proxy", cfg.getJSONArray("outbounds").getJSONObject(0).getString("tag"))
        assertEquals("vless", cfg.getJSONArray("outbounds").getJSONObject(0).getString("protocol"))
    }

    @Test fun windowsTunInbound() {
        val out = XrayConfig.outbound("vless://u@1.2.3.4:443?security=tls&sni=a.com")
        val tun = JSONObject(XrayConfig.full(out, iranDirect = true, socksPort = 10999)).getJSONArray("inbounds").getJSONObject(0)
        assertEquals("tun", tun.getString("tag"))
        val s = tun.getJSONObject("settings")
        assertEquals("X1", s.getString("name"))
        // 0.1.2: the halves too, so another adapter's 0.0.0.0/1 + 128.0.0.0/1 cannot win by a longer prefix
        assertEquals(listOf("0.0.0.0/0", "0.0.0.0/1", "128.0.0.0/1", "::/0", "::/1", "8000::/1"), s.getJSONArray("autoSystemRoutingTable").strs())
        // no interface picked (route table unreadable): Xray's own auto
        assertEquals("auto", s.getString("autoOutboundsInterface"))
        assertEquals(listOf("172.19.0.1/30", "fdfe:dcba:9876::1/126"), s.getJSONArray("gateway").strs())
        // the DNS Windows gets lies inside the gateway /30, as Xray requires with the WFP "dns" filter
        assertEquals(listOf("172.19.0.2"), s.getJSONArray("dns").strs())
        assertEquals(listOf("dns", "misconfigtun"), s.getJSONArray("autoSystemWfpBlockLeak").strs())
        assertTrue(tun.getJSONObject("sniffing").getBoolean("enabled"))
        val noWfp = JSONObject(XrayConfig.full(out, iranDirect = true, socksPort = 10999, wfp = false))
            .getJSONArray("inbounds").getJSONObject(0).getJSONObject("settings")
        assertFalse(noWfp.has("autoSystemWfpBlockLeak"))
        assertTrue(noWfp.has("autoSystemRoutingTable"))
        assertTrue(XrayConfig.isWfpError("proxy/tun: failed to add WFP filters > access denied"))
        assertFalse(XrayConfig.isWfpError("dial tcp: i/o timeout"))
    }

    // ---------------------------------------------------------------- 0.1.1

    @Test fun killSwitchQuicApiOptions() {
        val out = XrayConfig.outbound("vless://u@1.2.3.4:443?security=tls&sni=a.com")
        val cfg = JSONObject(XrayConfig.full(out, XrayConfig.Options(iranDirect = true, socksPort = 10999, killSwitch = true, blockQuic = true, apiPort = 10085)))
        val tun = cfg.getJSONArray("inbounds").getJSONObject(0).getJSONObject("settings")
        assertEquals(listOf("dns", "misconfigtun"), tun.getJSONArray("autoSystemWfpBlockLeak").strs())
        val api = cfg.getJSONObject("api")
        assertEquals("127.0.0.1:10085", api.getString("listen"))
        assertEquals(listOf("HandlerService"), api.getJSONArray("services").strs())
        val r = rules(cfg)
        // QUIC: last, and with an IP condition, so with IPIfNonMatch it only matches resolved foreign addresses
        // (the geoip:ir rule before it took the Iranian ones)
        val quic = r.last()
        assertEquals("udp", quic.getString("network")); assertEquals("443", quic.getString("port"))
        assertEquals("block", quic.getString("outboundTag"))
        assertEquals(listOf("0.0.0.0/0", "::/0"), quic.getJSONArray("ip").strs())
        assertTrue(r.size - 1 > ruleIndex(r, "ip", "geoip:ir"))
        assertEquals("IPIfNonMatch", cfg.getJSONObject("routing").getString("domainStrategy"))
        assertEquals("none", cfg.getJSONObject("log").getString("access"))
        // no catch-all tcp,udp rule any more
        assertTrue(r.none { it.optString("network") == "tcp,udp" })
        // defaults: no API, no QUIC rule, ordinary leak filters
        val plain = JSONObject(XrayConfig.full(out, XrayConfig.Options(iranDirect = false, socksPort = 10999)))
        assertFalse(plain.has("api"))
        assertTrue(rules(plain).none { it.optString("port") == "443" })
        assertEquals(listOf("dns", "misconfigtun"), plain.getJSONArray("inbounds").getJSONObject(0).getJSONObject("settings").getJSONArray("autoSystemWfpBlockLeak").strs())
        // QUIC block alone (Iranian sites off): it still needs the resolved pass
        val q = JSONObject(XrayConfig.full(out, XrayConfig.Options(iranDirect = false, socksPort = 10999, blockQuic = true)))
        assertEquals("IPIfNonMatch", q.getJSONObject("routing").getString("domainStrategy"))
    }

    // ---------------------------------------------------------------- 0.1.2

    @Test fun serverNameIsResolvedByXrayDirectNeverPinned() {
        val out = XrayConfig.outbound("vless://u@srv.example.com:443?security=reality&pbk=K&sni=www.microsoft.com&type=tcp")
        val cfg = JSONObject(XrayConfig.full(out, XrayConfig.Options(iranDirect = true, socksPort = 10999,
            localDns = XrayConfig.localDns(listOf("10.0.0.1")), serverNames = listOf("other.example.net", "9.9.9.9", "SRV.example.com."))))
        val proxy = outs(cfg)[0]
        // the name stays in the outbound; Xray resolves it with its own DNS
        assertEquals("srv.example.com", XrayConfig.serverAddress(proxy))
        assertEquals("UseIPv4", proxy.getJSONObject("streamSettings").getJSONObject("sockopt").getString("domainStrategy"))
        val sv = dnsServers(cfg).filterIsInstance<JSONObject>()
        val srv = sv.takeWhile { it.optString("tag") == XrayConfig.DNS_TAG_SERVER }
        // first in the list, so they win over the Iranian/tunnel resolvers for these names
        assertEquals(sv.filter { it.optString("tag") == XrayConfig.DNS_TAG_SERVER }, srv)
        // the network's resolver, then 8.8.4.4, then DoH; never 1.1.1.1/8.8.8.8 (those are the tunnel's)
        assertEquals(listOf("10.0.0.1", "8.8.4.4", "https://1.0.0.1/dns-query"), srv.map { it.getString("address") })
        assertTrue(srv.last().getBoolean("finalQuery")) // never falls back to the tunnel (it would wait on itself)
        assertTrue(srv.dropLast(1).none { it.optBoolean("finalQuery") })
        for (s in srv) {
            assertEquals(listOf("full:other.example.net", "full:srv.example.com"), s.getJSONArray("domains").strs())
            assertEquals(listOf("10.10.34.0/24", "198.18.0.0/15"), s.getJSONArray("unexpectedIPs").strs())
            assertTrue(s.getBoolean("skipFallback"))
        }
        val r = rules(cfg)
        assertEquals("direct", r.first { it.has("inboundTag") && it.getJSONArray("inboundTag").strs() == listOf(XrayConfig.DNS_TAG_SERVER) }.getString("outboundTag"))
        // an IP server needs none of it
        val ip = JSONObject(XrayConfig.full(XrayConfig.outbound("trojan://p@1.2.3.4:443"), XrayConfig.Options(socksPort = 1)))
        assertTrue(dnsServers(ip).filterIsInstance<JSONObject>().none { it.optString("tag") == XrayConfig.DNS_TAG_SERVER })
        // the API's outbound file resolves the same way
        val f = JSONObject(XrayConfig.outboundFile(out)).getJSONArray("outbounds").getJSONObject(0)
        assertEquals("UseIPv4", f.getJSONObject("streamSettings").getJSONObject("sockopt").getString("domainStrategy"))
        assertEquals(listOf("a.example.com", "xn--mgba3a4f16a.ir"), XrayConfig.serverDomains(listOf("A.example.com", "1.2.3.4", "[2001:db8::1]", "", "ایران.ir", "a.example.com")))
    }

    @Test fun outboundInterfaceAndFakeIpAnswers() {
        val out = XrayConfig.outbound("vless://u@1.2.3.4:443?security=tls&sni=a.com")
        val cfg = JSONObject(XrayConfig.full(out, XrayConfig.Options(iranDirect = true, socksPort = 10999, outIface = "PolNet",
            localDns = XrayConfig.localDns(listOf("10.0.0.1")))))
        assertEquals("PolNet", cfg.getJSONArray("inbounds").getJSONObject(0).getJSONObject("settings").getString("autoOutboundsInterface"))
        // the virtual resolver's fake 198.18.x answers are dropped, then TCI's resolvers are asked
        val ir = dnsServers(cfg).filterIsInstance<JSONObject>().filter { it.optString("tag") == "dns-ir" }
        assertEquals(listOf("10.0.0.1") + XrayConfig.IR_FALLBACK_DNS, ir.map { it.getString("address") })
        assertTrue(ir.all { it.getJSONArray("unexpectedIPs").strs().contains("198.18.0.0/15") })
    }

    @Test fun outboundFileForTheApi() {
        val o = JSONObject(XrayConfig.outboundFile(XrayConfig.outbound("vless://u@1.2.3.4:443?security=tls&sni=a.com")))
        val a = o.getJSONArray("outbounds")
        assertEquals(1, a.length())
        assertEquals("proxy", a.getJSONObject(0).getString("tag"))
    }

    @Test fun redactHidesSecrets() {
        val out = XrayConfig.outbound("vless://11111111-2222-3333-4444-555555555555@1.2.3.4:443?security=reality&pbk=PUBK&sid=abcd&sni=a.com&type=grpc&serviceName=secretsvc")
        val red = XrayConfig.redact(XrayConfig.full(out, iranDirect = true, socksPort = 1))
        assertFalse(red.contains("11111111-2222"))
        assertFalse(red.contains("PUBK"))
        assertFalse(red.contains("secretsvc"))
        assertTrue(red.contains("1.2.3.4")) // the server stays: it says where the connection goes
        assertTrue(red.contains("a.com"))
        val ss = XrayConfig.redact(XrayConfig.full(XrayConfig.outbound("ss://Y2hhY2hhMjAtaWV0Zi1wb2x5MTMwNTpzM2NyM3Q@1.2.3.4:8388#s"), iranDirect = false, socksPort = 1))
        assertFalse(ss.contains("s3cr3t"))
    }

    /** Writes the Windows configs for `xray run -test` when X1_DUMP names a directory. */
    @Test fun dumpWindowsConfigsForXrayTest() {
        val dir = System.getenv("X1_DUMP")?.let { java.io.File(it) }?.takeIf { it.isDirectory } ?: return
        val ov = XrayConfig.Overrides.of("vpn.example.com\ngeosite:google\n203.0.113.0/24", "direct.example.com\n198.51.100.7")
        val links = mapOf(
            "reality" to "vless://11111111-2222-3333-4444-555555555555@srv.example.com:443?security=reality&pbk=Gv4cZ2aT0H0bbV8Bqg5sk6dA2bOGlsyVkiANK6dDqhI&sni=www.microsoft.com&fp=chrome&type=tcp&flow=xtls-rprx-vision",
            "ws-tls" to "vmess://" + b64("""{"add":"cdn.example.net","port":"443","id":"11111111-2222-3333-4444-555555555555","net":"ws","path":"/p","host":"h.example.net","tls":"tls"}"""),
            "trojan-ip" to "trojan://pw@203.0.113.5:443?sni=a.example.com",
            "hy2" to "hy2://pw@h.example.com:443?sni=h.example.com",
        )
        for ((n, l) in links) {
            val o = XrayConfig.Options(iranDirect = true, socksPort = 10808, killSwitch = true, blockQuic = true, apiPort = 10085, outIface = "PolNet",
                overrides = ov, localDns = XrayConfig.localDns(listOf("10.0.0.1")), learned = listOf("www.digikala.com", "cdn.shop.example"),
                accessLog = java.io.File(dir, "$n.log").absolutePath, serverNames = listOf("srv.example.com", "cdn.example.net", "h.example.com", "203.0.113.5"))
            java.io.File(dir, "win-$n.json").writeText(XrayConfig.full(XrayConfig.outbound(l), o))
            java.io.File(dir, "win-$n-out.json").writeText(XrayConfig.outboundFile(XrayConfig.outbound(l)))
        }
        java.io.File(dir, "win-plain.json").writeText(XrayConfig.full(XrayConfig.outbound(links["reality"]!!), XrayConfig.Options(iranDirect = false, socksPort = 10808)))
        java.io.File(dir, "win-nogeo.json").writeText(XrayConfig.full(XrayConfig.outbound(links["ws-tls"]!!), XrayConfig.Options(iranDirect = true, geo = false, socksPort = 10808, overrides = ov)))
    }
}
