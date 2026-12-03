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

    @Test fun unsupported() {
        assertFalse(XrayConfig.supported("tuic://u:p@1.2.3.4:443"))
        assertTrue(XrayConfig.supported("hy2://p@1.2.3.4:443"))
        try { XrayConfig.outbound("tuic://u:p@1.2.3.4:443"); fail() } catch (_: UnsupportedLink) {}
        try { XrayConfig.outbound("vless://@1.2.3.4:443"); fail() } catch (_: UnsupportedLink) {}
    }

    private fun rules(cfg: JSONObject) = cfg.getJSONObject("routing").getJSONArray("rules").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    @Test fun fullConfigIranDirect() {
        val out = XrayConfig.outbound("vless://u@1.2.3.4:443?security=tls&sni=a.com")
        val cfg = JSONObject(XrayConfig.full(out, iranDirect = true, socksPort = 10999))
        val inb = cfg.getJSONArray("inbounds")
        assertEquals("tun", inb.getJSONObject(0).getString("protocol"))
        assertEquals("127.0.0.1", inb.getJSONObject(1).getString("listen"))
        assertEquals(10999, inb.getJSONObject(1).getInt("port"))
        assertEquals("proxy", cfg.getJSONArray("outbounds").getJSONObject(0).getString("tag"))
        val r = rules(cfg)
        assertEquals("dns-out", r[0].getString("outboundTag"))
        assertEquals("53", r[0].getString("port"))
        val dom = r.first { it.has("domain") }
        assertEquals("direct", dom.getString("outboundTag"))
        assertTrue(dom.getJSONArray("domain").strs().containsAll(listOf("geosite:category-ir", "domain:ir", "regexp:\\.ir$")))
        val ip = r.first { it.has("ip") }
        assertEquals(listOf("geoip:ir", "geoip:private"), ip.getJSONArray("ip").strs())
        assertEquals("direct", ip.getString("outboundTag"))
        assertEquals("proxy", r.last().getString("outboundTag"))
        assertEquals("IPIfNonMatch", cfg.getJSONObject("routing").getString("domainStrategy"))
    }

    @Test fun fullConfigEverythingProxied() {
        val out = XrayConfig.outbound("trojan://p@1.2.3.4:443")
        val cfg = JSONObject(XrayConfig.full(out, iranDirect = false, socksPort = 10808))
        val r = rules(cfg)
        assertNull(r.firstOrNull { it.has("domain") })
        val ip = r.first { it.has("ip") }
        assertEquals(listOf("geoip:private"), ip.getJSONArray("ip").strs())
        assertFalse(cfg.toString().contains("geoip:ir"))
        assertFalse(cfg.toString().contains("category-ir"))
    }

    @Test fun fullConfigWithoutGeoFiles() {
        val out = XrayConfig.outbound("vless://u@1.2.3.4:443?security=tls&sni=a.com")
        for (iran in listOf(true, false)) {
            val text = XrayConfig.full(out, iranDirect = iran, socksPort = 10999, geo = false)
            // nothing that makes Xray open geoip.dat or geosite.dat
            assertFalse(text.contains("geosite:"))
            assertFalse(text.contains("geoip:"))
            val r = rules(JSONObject(text))
            val ip = r.first { it.has("ip") }
            assertEquals("direct", ip.getString("outboundTag"))
            assertTrue(ip.getJSONArray("ip").strs().containsAll(listOf("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16", "127.0.0.0/8", "fc00::/7")))
            assertEquals("proxy", r.last().getString("outboundTag"))
            if (iran) {
                val dom = r.first { it.has("domain") }
                assertEquals("direct", dom.getString("outboundTag"))
                assertTrue(dom.getJSONArray("domain").strs().contains("regexp:\\.ir$"))
            } else assertNull(r.firstOrNull { it.has("domain") })
        }
        assertTrue(XrayConfig.isGeoError("common/geodata: failed to open geosite.dat > open C:\\Program Files\\X1\\app\\resources\\geosite.dat: no such file or directory"))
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
        assertEquals(listOf("0.0.0.0/0", "::/0"), s.getJSONArray("autoSystemRoutingTable").strs())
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
        assertEquals(listOf("allexceptlan", "misconfigtun"), tun.getJSONArray("autoSystemWfpBlockLeak").strs())
        val api = cfg.getJSONObject("api")
        assertEquals("127.0.0.1:10085", api.getString("listen"))
        assertEquals(listOf("HandlerService"), api.getJSONArray("services").strs())
        val r = rules(cfg)
        val quic = r.indexOfFirst { it.optString("network") == "udp" && it.optString("port") == "443" }
        assertTrue(quic > 0)
        assertEquals("block", r[quic].getString("outboundTag"))
        // after the direct rules (Iranian QUIC still goes direct), before the final proxy rule
        assertTrue(quic > r.indexOfFirst { it.optString("outboundTag") == "direct" })
        assertEquals(r.size - 2, quic)
        assertEquals("none", cfg.getJSONObject("log").getString("access"))
        // direct sites resolved by Xray's DNS (cached), Iranian names from the ISP resolver
        val direct = (0 until cfg.getJSONArray("outbounds").length()).map { cfg.getJSONArray("outbounds").getJSONObject(it) }.first { it.getString("tag") == "direct" }
        assertEquals("UseIPv4", direct.getJSONObject("settings").getString("domainStrategy"))
        val servers = cfg.getJSONObject("dns").getJSONArray("servers")
        assertEquals("localhost", servers.getJSONObject(0).getString("address"))
        assertEquals("1.1.1.1", servers.getString(1))
        // defaults: no API, no QUIC rule, ordinary leak filters; no localhost DNS without Iran direct
        val plain = JSONObject(XrayConfig.full(out, XrayConfig.Options(iranDirect = false, socksPort = 10999)))
        assertFalse(plain.has("api"))
        assertTrue(rules(plain).none { it.optString("port") == "443" })
        assertEquals(listOf("dns", "misconfigtun"), plain.getJSONArray("inbounds").getJSONObject(0).getJSONObject("settings").getJSONArray("autoSystemWfpBlockLeak").strs())
        assertEquals("1.1.1.1", plain.getJSONObject("dns").getJSONArray("servers").getString(0))
    }

    @Test fun pinKeepsTheNameWhereTheServerSeesIt() {
        // ws without host or sni: Xray would send Host = the address; pinned, it must still be the name
        val ws = XrayConfig.pin(XrayConfig.outbound("vmess://" + b64("""{"add":"srv.example.com","port":"80","id":"u","net":"ws","path":"/p","tls":""}""")), "198.51.100.7")
        assertEquals("198.51.100.7", vnext(ws).getString("address"))
        assertEquals("srv.example.com", ws.getJSONObject("streamSettings").getJSONObject("wsSettings").getString("host"))
        // TLS: the name was already the serverName; ws host stays empty (Xray takes the serverName)
        val tls = XrayConfig.pin(XrayConfig.outbound("vless://u@srv.example.com:443?security=tls&type=ws&path=%2F"), "198.51.100.7")
        assertEquals("srv.example.com", tls.getJSONObject("streamSettings").getJSONObject("tlsSettings").getString("serverName"))
        assertFalse(tls.getJSONObject("streamSettings").getJSONObject("wsSettings").has("host"))
        // gRPC + REALITY: the authority came from the address (Xray's gRPC ignores REALITY's serverName)
        val g = XrayConfig.pin(XrayConfig.outbound("vless://u@g.example.com:443?security=reality&pbk=K&sni=www.microsoft.com&type=grpc&serviceName=s"), "203.0.113.9")
        assertEquals("g.example.com", g.getJSONObject("streamSettings").getJSONObject("grpcSettings").getString("authority"))
        assertEquals("www.microsoft.com", g.getJSONObject("streamSettings").getJSONObject("realitySettings").getString("serverName"))
        // xhttp + REALITY: Xray takes REALITY's serverName, so no host is added
        val x = XrayConfig.pin(XrayConfig.outbound("vless://u@x.example.com:443?security=reality&pbk=K&sni=www.microsoft.com&type=xhttp&path=%2Fx"), "203.0.113.9")
        assertFalse(x.getJSONObject("streamSettings").getJSONObject("xhttpSettings").has("host"))
        // trojan / shadowsocks (servers[]) and hysteria2 (settings.address)
        val t = XrayConfig.pin(XrayConfig.outbound("trojan://pw@t.example.com:443"), "192.0.2.1")
        assertEquals("192.0.2.1", t.getJSONObject("settings").getJSONArray("servers").getJSONObject(0).getString("address"))
        assertEquals("t.example.com", t.getJSONObject("streamSettings").getJSONObject("tlsSettings").getString("serverName"))
        val h = XrayConfig.pin(XrayConfig.outbound("hy2://pw@h.example.com:443"), "192.0.2.2")
        assertEquals("192.0.2.2", h.getJSONObject("settings").getString("address"))
        assertEquals("h.example.com", h.getJSONObject("streamSettings").getJSONObject("tlsSettings").getString("serverName"))
        // an IP server is left alone
        val ip = XrayConfig.outbound("vless://u@1.2.3.4:443?security=tls&sni=a.com")
        assertEquals(ip.toString(), XrayConfig.pin(ip, "9.9.9.9").toString())
        assertEquals("1.2.3.4", XrayConfig.serverAddress(ip))
        assertTrue(XrayConfig.isIpLiteral("[2001:db8::1]"))
        assertFalse(XrayConfig.isIpLiteral("a.example.com"))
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
}
