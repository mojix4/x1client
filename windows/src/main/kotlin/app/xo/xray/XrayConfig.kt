package app.xo.xray

import app.xo.data.Links
import org.json.JSONArray
import org.json.JSONObject

/** A link the VPN tab cannot run; the message is shown to the user. */
class UnsupportedLink(msg: String) : Exception(msg)

/**
 * Share links (vless, vmess, trojan, ss, hysteria2) -> Xray-core JSON.
 * Pure Kotlin + org.json so it runs in unit tests. The field names follow
 * Xray-core 26.x (finalmask for mKCP, no allowInsecure).
 *
 * Windows copy of app/src/main/java/app/xo/xray/XrayConfig.kt: the link
 * parsing is the same; [full] has a Windows TUN inbound (Wintun, system
 * routes, interface binding, WFP leak filters) and [forDelay] a SOCKS inbound,
 * since here Xray runs as its own process (xray.exe) instead of a library.
 */
object XrayConfig {
    const val PROXY = "proxy"
    const val DIRECT = "direct"
    const val BLOCK = "block"
    const val DNS_OUT = "dns-out"
    const val TUN_IN = "tun"
    const val SOCKS_IN = "socks-in"

    /** Schemes the VPN tab can run. */
    fun supported(link: String): Boolean = link.substringBefore("://").lowercase() in
        setOf("vless", "vmess", "trojan", "ss", "hysteria2", "hy2")

    /** Why [link] cannot run in the VPN tab, or null when it can. */
    fun problem(link: String): String? = try { outbound(link); null } catch (e: UnsupportedLink) { e.message } catch (e: Exception) { "لینک خراب است" }

    /** One share link -> its "proxy" outbound. Throws [UnsupportedLink] with a readable reason. */
    fun outbound(link: String): JSONObject {
        val scheme = link.trim().substringBefore("://").lowercase()
        return when (scheme) {
            "vless" -> vless(link.trim())
            "trojan" -> trojan(link.trim())
            "vmess" -> vmess(link.trim())
            "ss" -> shadowsocks(link.trim())
            "hysteria2", "hy2" -> hysteria2(link.trim())
            "tuic" -> throw UnsupportedLink("TUIC در موتور Xray نیست")
            "wireguard", "wg" -> throw UnsupportedLink("وایرگارد در تب WireGuard روشن می‌شود")
            else -> throw UnsupportedLink("نوع لینک شناخته نشد: $scheme")
        }
    }

    // ---------------------------------------------------------------- protocols

    private fun vless(link: String): JSONObject {
        val u = Links.split(link) ?: throw UnsupportedLink("لینک vless خراب است")
        if (u.host.isEmpty() || u.user.isEmpty()) throw UnsupportedLink("لینک vless آدرس یا شناسه ندارد")
        val q = u.query
        val user = JSONObject().put("id", u.user).put("encryption", q["encryption"]?.ifBlank { null } ?: "none")
        q["flow"]?.takeIf { it.isNotBlank() }?.let { user.put("flow", it) }
        val settings = JSONObject().put("vnext", JSONArray().put(
            JSONObject().put("address", u.host).put("port", port(u.port)).put("users", JSONArray().put(user))
        ))
        val st = stream(StreamParams.fromQuery(q, u.host, defaultSecurity = "none"))
        if (!st.has("security") && user.getString("encryption") == "none" && isPublic(u.host)) throw UnsupportedLink(PLAIN_VLESS)
        return JSONObject().put("tag", PROXY).put("protocol", "vless").put("settings", settings).put("streamSettings", st)
    }

    private fun trojan(link: String): JSONObject {
        val u = Links.split(link) ?: throw UnsupportedLink("لینک trojan خراب است")
        if (u.host.isEmpty() || u.user.isEmpty()) throw UnsupportedLink("لینک trojan آدرس یا رمز ندارد")
        val q = u.query
        val server = JSONObject().put("address", u.host).put("port", port(u.port)).put("password", u.user)
        q["flow"]?.takeIf { it.isNotBlank() }?.let { server.put("flow", it) }
        val st = stream(StreamParams.fromQuery(q, u.host, defaultSecurity = "tls"))
        if (!st.has("security") && isPublic(u.host)) throw UnsupportedLink(PLAIN_TROJAN)
        return JSONObject().put("tag", PROXY).put("protocol", "trojan")
            .put("settings", JSONObject().put("servers", JSONArray().put(server))).put("streamSettings", st)
    }

    private fun vmess(link: String): JSONObject {
        val body = Links.b64(link.substringAfter("://").substringBefore('#')) ?: throw UnsupportedLink("لینک vmess خراب است")
        val j = try { JSONObject(body) } catch (_: Exception) { throw UnsupportedLink("لینک vmess خراب است") }
        val host = j.optString("add")
        val id = j.optString("id")
        if (host.isEmpty() || id.isEmpty()) throw UnsupportedLink("لینک vmess آدرس یا شناسه ندارد")
        val user = JSONObject().put("id", id).put("security", j.optString("scy").ifBlank { "auto" })
        val settings = JSONObject().put("vnext", JSONArray().put(
            JSONObject().put("address", host).put("port", port(j.optString("port").toIntOrNull() ?: 0)).put("users", JSONArray().put(user))
        ))
        val net = j.optString("net").ifBlank { "tcp" }.lowercase()
        val path = j.optString("path")
        val type = j.optString("type")
        val p = StreamParams(
            network = net,
            security = j.optString("tls").lowercase().let { if (it == "tls" || it == "reality") it else "none" },
            host = j.optString("host"),
            path = path,
            headerType = type,
            serviceName = if (net == "grpc") path else "",
            grpcMulti = net == "grpc" && type == "multi",
            seed = if (net == "kcp" || net == "mkcp") path else "",
            mode = j.optString("mode"),
            sni = j.optString("sni"),
            fp = j.optString("fp"),
            alpn = j.optString("alpn"),
            pbk = j.optString("pbk"),
            sid = j.optString("sid"),
            spx = j.optString("spx"),
            server = host,
        )
        return JSONObject().put("tag", PROXY).put("protocol", "vmess").put("settings", settings).put("streamSettings", stream(p))
    }

    private fun shadowsocks(link: String): JSONObject {
        var rest = link.substringAfter("://").substringBefore('#')
        val query = rest.substringAfter('?', "")
        rest = rest.substringBefore('?').trimEnd('/')
        if (query.split('&').any { it.startsWith("plugin=") && it.length > 7 }) throw UnsupportedLink("Shadowsocks با پلاگین پشتیبانی نمی‌شود")
        val userHost = if (rest.contains('@')) rest else Links.b64(rest) ?: throw UnsupportedLink("لینک ss خراب است")
        var user = Links.dec(userHost.substringBeforeLast('@'))
        if (!user.contains(':')) user = Links.b64(user) ?: user
        val hp = userHost.substringAfterLast('@')
        val host: String
        val port: Int
        if (hp.startsWith("[")) {
            host = hp.substringAfter('[').substringBefore(']'); port = hp.substringAfter("]:", "").toIntOrNull() ?: 0
        } else {
            host = hp.substringBeforeLast(':'); port = hp.substringAfterLast(':').toIntOrNull() ?: 0
        }
        val method = user.substringBefore(':')
        val pass = user.substringAfter(':', "")
        if (host.isEmpty() || method.isEmpty() || pass.isEmpty()) throw UnsupportedLink("لینک ss ناقص است")
        val server = JSONObject().put("address", host).put("port", port(port)).put("method", method).put("password", pass)
        return JSONObject().put("tag", PROXY).put("protocol", "shadowsocks")
            .put("settings", JSONObject().put("servers", JSONArray().put(server)))
            .put("streamSettings", JSONObject().put("network", "raw"))
    }

    private fun hysteria2(link: String): JSONObject {
        val u = Links.split(link) ?: throw UnsupportedLink("لینک hysteria2 خراب است")
        if (u.host.isEmpty()) throw UnsupportedLink("لینک hysteria2 آدرس ندارد")
        val q = u.query
        val auth = u.user
        val tls = JSONObject().put("serverName", (q["sni"] ?: q["peer"])?.ifBlank { null } ?: u.host)
            .put("alpn", JSONArray().put("h3"))
        (q["pinsha256"] ?: q["pcs"])?.takeIf { it.isNotBlank() }?.let { tls.put("pinnedPeerCertSha256", it) }
        q["vcn"]?.takeIf { it.isNotBlank() }?.let { tls.put("verifyPeerCertByName", it) }
        val stream = JSONObject().put("network", "hysteria")
            .put("hysteriaSettings", JSONObject().put("version", 2).put("auth", auth))
            .put("security", "tls").put("tlsSettings", tls)
        val obfs = q["obfs"] ?: ""
        val obfsPass = q["obfs-password"] ?: ""
        if (obfsPass.isNotEmpty() && obfs.lowercase() != "none") {
            stream.put("finalmask", JSONObject().put("udp", JSONArray().put(
                JSONObject().put("type", "salamander").put("settings", JSONObject().put("password", obfsPass))
            )))
        }
        val settings = JSONObject().put("version", 2).put("address", u.host).put("port", port(u.port))
        return JSONObject().put("tag", PROXY).put("protocol", "hysteria").put("settings", settings).put("streamSettings", stream)
    }

    private fun port(p: Int) = if (p in 1..65535) p else 443

    // Xray-core 26.x refuses these outright ("prohibited unless the server address is a private IP or domain")
    private const val PLAIN_VLESS = "Xray اجازه نمی‌دهد vless بدون TLS/REALITY به سرور عمومی وصل شود؛ از کانفیگ TLS یا REALITY استفاده کنید"
    private const val PLAIN_TROJAN = "Xray اجازه نمی‌دهد trojan بدون TLS به سرور عمومی وصل شود"

    /** Not a private/loopback/link-local address or a local-only name (same idea as Xray's own check). */
    fun isPublic(host: String): Boolean {
        val h = host.lowercase().trimEnd('.')
        if (h == "localhost" || listOf(".local", ".lan", ".localhost", ".internal", ".home.arpa", ".localdomain").any { h.endsWith(it) }) return false
        val v4 = h.split('.').mapNotNull { it.toIntOrNull() }
        if (v4.size == 4 && h.count { it == '.' } == 3) {
            val (a, b) = v4
            return !(a == 10 || a == 127 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254))
        }
        if (h.contains(':')) return !(h.startsWith("fc") || h.startsWith("fd") || h.startsWith("fe80") || h == "::1")
        return true
    }

    // ---------------------------------------------------------------- transport + security

    data class StreamParams(
        val network: String = "tcp",
        val security: String = "none",
        val host: String = "",
        val path: String = "",
        val headerType: String = "",
        val serviceName: String = "",
        val authority: String = "",
        val grpcMulti: Boolean = false,
        val seed: String = "",
        val mode: String = "",
        val extra: String = "",
        val sni: String = "",
        val fp: String = "",
        val alpn: String = "",
        val pbk: String = "",
        val sid: String = "",
        val spx: String = "",
        val pqv: String = "",
        val pcs: String = "",
        val vcn: String = "",
        val ech: String = "",
        val server: String = "",
    ) {
        companion object {
            fun fromQuery(q: Map<String, String>, server: String, defaultSecurity: String): StreamParams {
                fun g(vararg k: String) = k.firstNotNullOfOrNull { q[it]?.takeIf { v -> v.isNotBlank() } } ?: ""
                val net = g("type", "network").ifEmpty { "tcp" }.lowercase()
                return StreamParams(
                    network = net,
                    security = g("security").lowercase().ifEmpty { defaultSecurity },
                    host = g("host"),
                    path = g("path"),
                    headerType = g("headertype"),
                    serviceName = g("servicename").ifEmpty { if (net == "grpc") g("path") else "" },
                    authority = g("authority"),
                    grpcMulti = g("mode") == "multi",
                    seed = g("seed"),
                    mode = g("mode"),
                    extra = g("extra"),
                    sni = g("sni", "peer"),
                    fp = g("fp"),
                    alpn = g("alpn"),
                    pbk = g("pbk", "publickey"),
                    sid = g("sid", "shortid"),
                    spx = g("spx", "spiderx"),
                    pqv = g("pqv"),
                    pcs = g("pcs", "pinsha256"),
                    vcn = g("vcn"),
                    ech = g("ech"),
                    server = server,
                )
            }
        }
    }

    fun stream(p: StreamParams): JSONObject {
        val s = JSONObject()
        var hostSni = ""
        when (p.network) {
            "tcp", "raw", "" -> {
                s.put("network", "raw")
                if (p.headerType == "http") {
                    val hosts = p.host.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    val paths = p.path.split(',').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { listOf("/") }
                    val headers = JSONObject()
                    if (hosts.isNotEmpty()) headers.put("Host", JSONArray(hosts))
                    s.put("rawSettings", JSONObject().put("header", JSONObject().put("type", "http")
                        .put("request", JSONObject().put("version", "1.1").put("method", "GET").put("path", JSONArray(paths)).put("headers", headers))))
                    hostSni = hosts.firstOrNull() ?: ""
                }
            }
            "ws", "websocket" -> {
                s.put("network", "ws")
                s.put("wsSettings", JSONObject().put("path", p.path.ifEmpty { "/" }).apply { if (p.host.isNotEmpty()) put("host", p.host) })
                hostSni = p.host
            }
            "httpupgrade" -> {
                s.put("network", "httpupgrade")
                s.put("httpupgradeSettings", JSONObject().put("path", p.path.ifEmpty { "/" }).apply { if (p.host.isNotEmpty()) put("host", p.host) })
                hostSni = p.host
            }
            "xhttp", "splithttp" -> {
                s.put("network", "xhttp")
                val x = JSONObject().put("path", p.path.ifEmpty { "/" })
                if (p.host.isNotEmpty()) x.put("host", p.host)
                if (p.mode.isNotEmpty()) x.put("mode", p.mode)
                if (p.extra.isNotEmpty()) {
                    val e = try { JSONObject(p.extra) } catch (_: Exception) { throw UnsupportedLink("پارامتر extra در xhttp خراب است") }
                    x.put("extra", e)
                }
                s.put("xhttpSettings", x)
                hostSni = p.host
            }
            "grpc", "gun" -> {
                s.put("network", "grpc")
                val g = JSONObject().put("serviceName", p.serviceName).put("multiMode", p.grpcMulti)
                    .put("idle_timeout", 60).put("health_check_timeout", 20)
                if (p.authority.isNotEmpty()) g.put("authority", p.authority)
                s.put("grpcSettings", g)
                hostSni = p.authority
            }
            "kcp", "mkcp" -> {
                s.put("network", "kcp")
                s.put("kcpSettings", JSONObject())
                // mKCP's old header/seed now live in finalmask (Xray-core 25.12+)
                val masks = JSONArray()
                masks.put(JSONObject().put("type", "mkcp-legacy").apply {
                    if (p.seed.isNotEmpty()) put("settings", JSONObject().put("value", p.seed))
                })
                if (p.headerType.isNotEmpty() && p.headerType != "none") {
                    val h = if (p.headerType == "wechat-video") "wechat" else p.headerType
                    masks.put(JSONObject().put("type", "mkcp-legacy").put("settings", JSONObject().put("header", h).apply {
                        if (h == "dns" && p.host.isNotEmpty()) put("value", p.host)
                    }))
                }
                s.put("finalmask", JSONObject().put("udp", masks))
            }
            "h2", "http", "quic" -> throw UnsupportedLink("ترنسپورت ${p.network} از Xray حذف شده است")
            else -> throw UnsupportedLink("ترنسپورت ناشناخته: ${p.network}")
        }

        when (p.security) {
            "", "none" -> {}
            "tls", "xtls" -> {
                s.put("security", "tls")
                val t = JSONObject()
                sniOf(p, hostSni).takeIf { it.isNotEmpty() }?.let { t.put("serverName", it) }
                if (p.fp.isNotEmpty()) t.put("fingerprint", p.fp)
                alpn(p.alpn)?.let { t.put("alpn", it) }
                if (p.pcs.isNotEmpty()) t.put("pinnedPeerCertSha256", p.pcs)
                if (p.vcn.isNotEmpty()) t.put("verifyPeerCertByName", p.vcn)
                if (p.ech.isNotEmpty()) t.put("echConfigList", p.ech)
                s.put("tlsSettings", t)
            }
            "reality" -> {
                if (s.getString("network") !in setOf("raw", "xhttp", "grpc")) throw UnsupportedLink("REALITY فقط با tcp، xhttp و grpc کار می‌کند")
                if (p.pbk.isEmpty()) throw UnsupportedLink("کانفیگ REALITY کلید عمومی (pbk) ندارد")
                s.put("security", "reality")
                val r = JSONObject().put("publicKey", p.pbk).put("fingerprint", p.fp.ifEmpty { "chrome" })
                sniOf(p, hostSni).takeIf { it.isNotEmpty() }?.let { r.put("serverName", it) }
                if (p.sid.isNotEmpty()) r.put("shortId", p.sid)
                if (p.spx.isNotEmpty()) r.put("spiderX", p.spx)
                if (p.pqv.isNotEmpty()) r.put("mldsa65Verify", p.pqv)
                s.put("realitySettings", r)
            }
            else -> throw UnsupportedLink("security ناشناخته: ${p.security}")
        }
        return s
    }

    private fun isIp(h: String) = h.matches(Regex("""\d+\.\d+\.\d+\.\d+""")) || h.contains(':')

    /** sni, else the transport's host header, else the server name when it is a domain. */
    private fun sniOf(p: StreamParams, hostSni: String): String = when {
        p.sni.isNotEmpty() -> p.sni
        hostSni.isNotEmpty() && !isIp(hostSni) -> hostSni.substringBefore(',').trim()
        p.server.isNotEmpty() && !isIp(p.server) -> p.server
        else -> ""
    }

    private fun alpn(s: String): JSONArray? = s.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        .takeIf { it.isNotEmpty() }?.let { JSONArray(it) }

    // ---------------------------------------------------------------- whole config

    val IR_DOMAINS = listOf("geosite:category-ir", "domain:ir", "regexp:\\.ir$")
    val IR_IPS = listOf("geoip:ir", "geoip:private")

    /** Without geoip.dat/geosite.dat: only rules Xray can match with no files. */
    val IR_DOMAINS_NOGEO = listOf("domain:ir", "regexp:\\.ir$")
    val PRIVATE_CIDRS = listOf(
        "0.0.0.0/8", "10.0.0.0/8", "100.64.0.0/10", "127.0.0.0/8", "169.254.0.0/16", "172.16.0.0/12",
        "192.0.0.0/24", "192.168.0.0/16", "198.18.0.0/15", "224.0.0.0/4", "255.255.255.255/32",
        "::1/128", "fc00::/7", "fe80::/10",
    )

    /** The geo files the routing needs (next to xray.exe, or in XRAY_LOCATION_ASSET). */
    val GEO_FILES = listOf("geoip.dat", "geosite.dat")

    /** True when a start error is about the geo files (missing or unreadable). */
    fun isGeoError(msg: String?): Boolean {
        val m = msg ?: return false
        return m.contains("geosite") || m.contains("geoip") || m.contains("geodata") || m.contains(".dat")
    }

    /**
     * Config for one "real delay" test (like v2rayN): a SOCKS inbound on
     * 127.0.0.1:[socksPort] and the proxy outbound only, no routing, so it
     * needs no geo files. The app then fetches generate_204 through the port.
     */
    fun forDelay(proxy: JSONObject, socksPort: Int): String = JSONObject()
        .put("log", JSONObject().put("loglevel", "none"))
        .put("inbounds", JSONArray().put(JSONObject().put("tag", SOCKS_IN).put("listen", "127.0.0.1").put("port", socksPort)
            .put("protocol", "socks").put("settings", JSONObject().put("auth", "noauth").put("udp", false))))
        .put("outbounds", JSONArray().put(JSONObject(proxy.toString()).put("tag", PROXY))
            .put(JSONObject().put("tag", DIRECT).put("protocol", "freedom")))
        .toString()

    /** The TUN adapter on Windows (Wintun). */
    const val TUN_NAME = "X1"
    const val TUN_GATEWAY4 = "172.19.0.1/30"
    const val TUN_GATEWAY6 = "fdfe:dcba:9876::1/126"
    /** The TUN's own subnets: X1's kill switch lets out what has a local address in them. */
    const val TUN_NET4 = "172.19.0.0/30"
    const val TUN_NET6 = "fdfe:dcba:9876::/126"
    /** The DNS server Windows is given on the TUN: inside the /30, so its queries enter the TUN and go to Xray's DNS. */
    const val TUN_DNS = "172.19.0.2"
    /**
     * WFP filters Xray adds while the TUN runs (removed when it stops): no DNS
     * leak past the TUN ("dns" = 53, 853 and Windows' DNS Client service), no
     * IP version that bypasses it ("misconfigtun").
     */
    val WFP_BLOCK = listOf("dns", "misconfigtun")
    /** With the kill switch: nothing but the local network leaves outside the TUN while Xray runs ("allexceptlan" includes "dns"). */
    val WFP_BLOCK_ALL = listOf("allexceptlan", "misconfigtun")
    const val API_TAG = "api"

    /** True when a start error is about the WFP leak filters (then X1 retries without them). */
    fun isWfpError(msg: String?): Boolean {
        val m = msg?.lowercase() ?: return false
        return m.contains("wfp") || m.contains("filtering platform") || m.contains("fwpm")
    }

    /** What the Windows config is built with besides the outbound. */
    data class Options(
        val iranDirect: Boolean = true,
        val socksPort: Int = 10808,
        val mtu: Int = 1500,
        val geo: Boolean = true,
        /** Xray's own WFP leak filters (false: fallback when they cannot be added) */
        val wfp: Boolean = true,
        /** stricter WFP values while Xray runs: everything but the LAN stays in the TUN */
        val killSwitch: Boolean = false,
        /** UDP 443 (QUIC) to foreign sites is refused, so browsers and YouTube use TCP at once */
        val blockQuic: Boolean = false,
        /** Xray's API (HandlerService) on 127.0.0.1:apiPort, for switching the outbound in place; 0 = none */
        val apiPort: Int = 0,
    )

    fun full(proxy: JSONObject, iranDirect: Boolean, socksPort: Int, mtu: Int = 1500, geo: Boolean = true, wfp: Boolean = true): String =
        full(proxy, Options(iranDirect = iranDirect, socksPort = socksPort, mtu = mtu, geo = geo, wfp = wfp))

    /**
     * The whole Xray config for Windows: a Wintun TUN inbound that takes all
     * IPv4/IPv6 traffic (autoSystemRoutingTable 0.0.0.0/0 and ::/0; Xray binds
     * its own sockets to the real interface so they do not loop back), a local
     * SOCKS inbound (127.0.0.1 only) the app uses for its live ping and exit IP,
     * DNS port 53 hijacked into Xray's own DNS, and the routing:
     * iranDirect = Iranian sites (geosite:category-ir, .ir, geoip:ir) and
     * private ranges go direct; otherwise only private ranges do.
     * geo = false when geoip.dat/geosite.dat are missing: the geo rules are
     * dropped (only .ir domains and private CIDRs stay) so the core still starts.
     *
     * The proxy outbound should already be [pin]ned to an IP: a server name left
     * in it is looked up by Xray for every new connection through the real
     * adapter's DNS (Windows' cache is bypassed under the WFP DNS filters),
     * which on a slow or filtered ISP resolver makes everything crawl or stop.
     */
    fun full(proxy: JSONObject, o: Options): String {
        val geo = o.geo
        val sniff = JSONObject().put("enabled", true).put("destOverride", JSONArray(listOf("http", "tls", "quic")))
        val leaks = if (o.killSwitch) WFP_BLOCK_ALL else WFP_BLOCK
        val inbounds = JSONArray()
            .put(JSONObject().put("tag", TUN_IN).put("protocol", "tun")
                .put("settings", JSONObject().put("name", TUN_NAME).put("mtu", o.mtu).put("userLevel", 8)
                    .put("gateway", JSONArray(listOf(TUN_GATEWAY4, TUN_GATEWAY6)))
                    .put("dns", JSONArray().put(TUN_DNS))
                    .put("autoSystemRoutingTable", JSONArray(listOf("0.0.0.0/0", "::/0")))
                    .put("autoOutboundsInterface", "auto")
                    .apply { if (o.wfp) put("autoSystemWfpBlockLeak", JSONArray(leaks)) })
                .put("sniffing", sniff))
            .put(JSONObject().put("tag", SOCKS_IN).put("listen", "127.0.0.1").put("port", o.socksPort).put("protocol", "socks")
                .put("settings", JSONObject().put("auth", "noauth").put("udp", false).put("userLevel", 8))
                .put("sniffing", sniff))
        val outbounds = JSONArray()
            .put(JSONObject(proxy.toString()).put("tag", PROXY))
            // Xray's own DNS (cached) for direct sites instead of a lookup per connection
            .put(JSONObject().put("tag", DIRECT).put("protocol", "freedom").put("settings", JSONObject().put("domainStrategy", "UseIPv4")))
            .put(JSONObject().put("tag", BLOCK).put("protocol", "blackhole"))
            .put(JSONObject().put("tag", DNS_OUT).put("protocol", "dns"))

        val rules = JSONArray()
        rules.put(JSONObject().put("inboundTag", JSONArray().put(TUN_IN)).put("port", "53").put("outboundTag", DNS_OUT))
        // the app's own exit-IP check always goes through the server
        rules.put(JSONObject().put("inboundTag", JSONArray().put(SOCKS_IN)).put("outboundTag", PROXY))
        if (o.iranDirect) {
            rules.put(JSONObject().put("domain", JSONArray(if (geo) IR_DOMAINS else IR_DOMAINS_NOGEO)).put("outboundTag", DIRECT))
            rules.put(JSONObject().put("ip", JSONArray(if (geo) IR_IPS else PRIVATE_CIDRS)).put("outboundTag", DIRECT))
        } else {
            rules.put(JSONObject().put("ip", if (geo) JSONArray().put("geoip:private") else JSONArray(PRIVATE_CIDRS)).put("outboundTag", DIRECT))
        }
        // QUIC through a TCP-based tunnel is often far slower than TCP (and some servers drop UDP): refused, the
        // browser or app falls back to TCP right away
        if (o.blockQuic) rules.put(JSONObject().put("network", "udp").put("port", "443").put("outboundTag", BLOCK))
        rules.put(JSONObject().put("network", "tcp,udp").put("outboundTag", PROXY))

        val servers = JSONArray()
        // Iranian names from the ISP's resolver (Iranian CDNs answer by location), through the real adapter, cached
        if (o.iranDirect && geo) servers.put(JSONObject().put("address", "localhost").put("domains", JSONArray(IR_DOMAINS.take(2))).put("skipFallback", true))
        servers.put("1.1.1.1").put("8.8.8.8")
        val dns = JSONObject().put("servers", servers).put("queryStrategy", "UseIPv4")
        val root = JSONObject()
            .put("log", JSONObject().put("loglevel", "warning").put("access", "none"))
            .put("policy", JSONObject().put("levels", JSONObject().put("8", JSONObject()
                .put("handshake", 4).put("connIdle", 300).put("uplinkOnly", 1).put("downlinkOnly", 1))))
            .put("dns", dns)
            .put("inbounds", inbounds)
            .put("outbounds", outbounds)
            // IPIfNonMatch: a sniffed domain that no domain rule takes is resolved once more, so geoip:ir still applies
            .put("routing", JSONObject().put("domainStrategy", if (o.iranDirect) "IPIfNonMatch" else "AsIs").put("rules", rules))
        if (o.apiPort > 0) root.put("api", JSONObject().put("tag", API_TAG).put("listen", "127.0.0.1:${o.apiPort}").put("services", JSONArray().put("HandlerService")))
        return root.toString(2)
    }

    /** A config file for `xray api ado`: just this outbound, tagged "proxy". */
    fun outboundFile(proxy: JSONObject): String =
        JSONObject().put("outbounds", JSONArray().put(JSONObject(proxy.toString()).put("tag", PROXY))).toString(2)

    // ---------------------------------------------------------------- server address

    /** The server address of an outbound (vnext/servers/hysteria), or "". */
    fun serverAddress(proxy: JSONObject): String {
        val s = proxy.optJSONObject("settings") ?: return ""
        s.optJSONArray("vnext")?.optJSONObject(0)?.optString("address")?.let { if (it.isNotEmpty()) return it }
        s.optJSONArray("servers")?.optJSONObject(0)?.optString("address")?.let { if (it.isNotEmpty()) return it }
        return s.optString("address")
    }

    fun isIpLiteral(h: String) = isIp(h.trim('[', ']'))

    /**
     * A copy of [proxy] that dials [ip] instead of its server name, with the
     * name kept where the server sees it: TLS/REALITY serverName, and the
     * Host of ws, httpupgrade, xhttp and the gRPC authority when the link left
     * them empty (Xray would otherwise put the IP there). Nothing changes when
     * the server is already an IP.
     */
    fun pin(proxy: JSONObject, ip: String): JSONObject {
        val p = JSONObject(proxy.toString())
        val name = serverAddress(p)
        if (name.isEmpty() || isIpLiteral(name) || ip.isEmpty()) return p
        val s = p.getJSONObject("settings")
        val target = s.optJSONArray("vnext")?.optJSONObject(0) ?: s.optJSONArray("servers")?.optJSONObject(0) ?: s
        target.put("address", ip)
        val st = p.optJSONObject("streamSettings") ?: return p
        st.optJSONObject("tlsSettings")?.let { if (it.optString("serverName").isEmpty()) it.put("serverName", name) }
        st.optJSONObject("realitySettings")?.let { if (it.optString("serverName").isEmpty()) it.put("serverName", name) }
        // where Xray takes the Host from when the link left it empty: TLS serverName (xhttp: REALITY's too), then the address
        val tlsSni = st.optJSONObject("tlsSettings")?.optString("serverName").orEmpty()
        val realitySni = st.optJSONObject("realitySettings")?.optString("serverName").orEmpty()
        for (k in listOf("wsSettings", "httpupgradeSettings")) {
            st.optJSONObject(k)?.let { if (it.optString("host").isEmpty() && tlsSni.isEmpty()) it.put("host", name) }
        }
        st.optJSONObject("xhttpSettings")?.let { if (it.optString("host").isEmpty() && tlsSni.isEmpty() && realitySni.isEmpty()) it.put("host", name) }
        st.optJSONObject("grpcSettings")?.let { if (it.optString("authority").isEmpty() && tlsSni.isEmpty()) it.put("authority", name) }
        return p
    }

    // ---------------------------------------------------------------- diagnostics

    private val SECRET_KEYS = setOf("id", "password", "auth", "pass", "publicKey", "shortId", "mldsa65Verify", "pinnedPeerCertSha256", "value", "seed", "privateKey", "echConfigList")

    /** [config] (Xray JSON) with user ids, passwords, keys and paths hidden, for the diagnostics report. */
    fun redact(config: String): String {
        fun walk(v: Any?): Any? = when (v) {
            is JSONObject -> { for (k in v.keySet().toList()) {
                val x = v.get(k)
                if (k in SECRET_KEYS && (x is String || x is Number)) v.put(k, "***")
                else if (k == "path" && x is String && x.length > 1) v.put(k, "/***")
                else if (k == "serviceName" && x is String && x.isNotEmpty()) v.put(k, "***")
                else walk(x)
            }; v }
            is JSONArray -> { for (i in 0 until v.length()) walk(v.get(i)); v }
            else -> v
        }
        return try { (walk(JSONObject(config)) as JSONObject).toString(2) } catch (_: Exception) { "(config unreadable)" }
    }
}
