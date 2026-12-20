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
                    // 3x-ui emits extra={"mode":"auto"}; mode is a top-level
                    // xhttpSettings field, not an extra field.
                    e.remove("mode")
                    if (e.length() > 0) x.put("extra", e)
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

    /**
     * 0.1.2 (Android 0.4.3): Iranian traffic is picked by destination IP only
     * (geoip:ir), never by domain suffix: many .ir sites sit behind Cloudflare
     * or on filtered servers abroad and fail when sent direct. Domains are used
     * only to pick which resolver answers (so the IP reflects what Iran sees),
     * never to route.
     */
    val IR_IPS = listOf("geoip:ir", "geoip:private")

    /** Names resolved by the Iranian resolver (DNS only, not routing). */
    val IR_DNS_DOMAINS = listOf("domain:ir", "geosite:category-ir")
    val IR_DNS_DOMAINS_NOGEO = listOf("domain:ir")

    /** Resolvers for everything else; their queries always go through the tunnel. */
    val REMOTE_DNS = listOf("1.1.1.1", "8.8.8.8")

    /** Used for Iranian names after (or instead of) the network's own resolver (TCI/ITC). */
    val IR_FALLBACK_DNS = listOf("217.218.127.127", "217.218.155.155")

    /**
     * Resolvers for the VPN server's own name, asked DIRECT (outside the
     * tunnel, which cannot carry its own lookup): the network's resolver first,
     * then these. Deliberately other addresses than [REMOTE_DNS], so the DNS
     * log (learning) can tell tunnel answers from direct ones. The last one is
     * DoH, for networks that tamper with plain DNS to foreign resolvers.
     */
    val SERVER_DNS = listOf("8.8.4.4", "https://1.0.0.1/dns-query")

    /** Public resolvers abroad: not "what Iran sees", so never used as the local resolver. */
    private val FOREIGN_PUBLIC_DNS = setOf(
        "1.1.1.1", "1.0.0.1", "8.8.8.8", "8.8.4.4", "9.9.9.9", "149.112.112.112",
        "208.67.222.222", "208.67.220.220", "94.140.14.14", "94.140.15.15", "4.2.2.4", "4.2.2.2",
    )

    /** Iran's filtering answers (peyvandha): dropped from the Iranian resolver's replies so the name is asked again through the tunnel. */
    val IR_SINKHOLE = listOf("10.10.34.0/24")

    /**
     * Answers no real resolver gives: 198.18.0.0/15 is where fake-IP DNS
     * (tun2proxy's virtual DNS, Clash/sing-box fake-ip...) hands out addresses
     * that only mean something inside that program and go stale when it
     * restarts. Such an answer is dropped and the next resolver is asked.
     */
    val FAKE_IP = listOf("198.18.0.0/15")

    /** DNS tags: queries the built-in DNS sends carry these as inboundTag in routing. */
    const val DNS_TAG_REMOTE = "dns-remote"
    const val DNS_TAG_IR = "dns-ir"
    const val DNS_TAG_SERVER = "dns-server"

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
     * The outbound network's own resolvers (IPv4), filtered to ones that may
     * answer like Iran does (not loopback, not X1's TUN DNS, not a public
     * resolver abroad), at most two, then [IR_FALLBACK_DNS]. A virtual resolver
     * (fake-IP) is kept: its answers are dropped ([FAKE_IP]) and the next one is asked.
     */
    fun localDns(candidates: List<String>): List<String> = (candidates.map { it.trim() }
        .filter { ipv4(it) && !it.startsWith("127.") && !it.startsWith("0.") && it != TUN_DNS && !it.startsWith("172.19.0.") && it !in FOREIGN_PUBLIC_DNS }
        .distinct().take(2) + IR_FALLBACK_DNS).distinct()

    /** A user list ("همیشه از VPN" / "همیشه مستقیم"), split into Xray domain and ip matchers. */
    data class UserList(val domains: List<String> = emptyList(), val ips: List<String> = emptyList(), val bad: List<String> = emptyList()) {
        val isEmpty get() = domains.isEmpty() && ips.isEmpty()
    }

    /** The two override lists, one entry per line. [alwaysVpn] wins over everything that would go direct. */
    data class Overrides(val alwaysVpn: UserList = UserList(), val alwaysDirect: UserList = UserList()) {
        companion object {
            fun of(alwaysVpn: String, alwaysDirect: String) = Overrides(parseList(alwaysVpn), parseList(alwaysDirect))
        }
    }

    private val DOMAIN_PREFIXES = listOf("domain:", "full:", "keyword:", "regexp:", "geosite:")
    private val LABEL = Regex("^[a-z0-9_]([a-z0-9_-]{0,61}[a-z0-9_])?$")

    /**
     * One entry per line: a domain (its subdomains too; a pasted URL, "*.x" or
     * ".x" is fine), an IPv4/IPv6 address or CIDR, or a raw Xray matcher
     * (domain:, full:, keyword:, regexp:, geosite:, geoip:). "#" starts a comment.
     * (Same as the Android app.)
     */
    fun parseList(text: String): UserList {
        val domains = ArrayList<String>(); val ips = ArrayList<String>(); val bad = ArrayList<String>()
        for (raw in text.split('\n', '\r')) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) continue
            val low = line.lowercase()
            when {
                low.startsWith("geoip:") -> if (low.length > 6) ips += low else bad += line
                low.startsWith("regexp:") -> if (line.length > 7 && validRegex(line.substring(7))) domains += "regexp:" + line.substring(7) else bad += line
                DOMAIN_PREFIXES.any { low.startsWith(it) } -> {
                    val pfx = DOMAIN_PREFIXES.first { low.startsWith(it) }
                    val v = low.substring(pfx.length)
                    val ok = when (pfx) { "domain:", "full:" -> host(v) != null; else -> v.isNotEmpty() }
                    if (ok) domains += if (pfx == "domain:" || pfx == "full:") pfx + host(v)!! else pfx + v else bad += line
                }
                else -> {
                    val ip = cidr(low)
                    if (ip != null) { ips += ip; continue }
                    // an address with a broken prefix ("1.2.3.4/40") is not a URL path
                    if (!low.contains("://") && cidr(low.substringBefore('/')) != null) { bad += line; continue }
                    var h = low.substringAfter("://")
                    h = h.substringBefore('/').substringBefore('?').substringAfterLast('@')
                    if (h.count { it == ':' } == 1) h = h.substringBefore(':')
                    h = h.removePrefix("*.").removePrefix(".").trimEnd('.')
                    val ip2 = cidr(h)
                    when {
                        ip2 != null -> ips += ip2
                        host(h) != null -> domains += "domain:" + host(h)!!
                        else -> bad += line
                    }
                }
            }
        }
        return UserList(domains.distinct(), ips.distinct(), bad)
    }

    private fun validRegex(r: String) = try { Regex(r); r.isNotEmpty() } catch (_: Exception) { false }

    /** A valid hostname in ASCII (IDN like ایران.ir becomes xn--), or null. */
    private fun host(h: String): String? {
        if (h.isEmpty() || h.length > 253) return null
        val a = try { java.net.IDN.toASCII(h, java.net.IDN.ALLOW_UNASSIGNED).lowercase() } catch (_: Exception) { return null }
        if (a.isEmpty() || cidr(a) != null) return null
        return if (a.split('.').all { LABEL.matches(it) }) a else null
    }

    private fun ipv4(s: String): Boolean {
        val p = s.split('.')
        return p.size == 4 && p.all { o -> o.isNotEmpty() && o.length <= 3 && o.all { it.isDigit() } && o.toInt() <= 255 }
    }

    private fun ipv6(s: String): Boolean {
        if (!s.contains(':') || s.count { it == ':' } < 2) return false
        if (!s.all { it.isDigit() || it in 'a'..'f' || it == ':' || it == '.' }) return false
        if (s.split("::").size > 2) return false
        return s.split(':').all { it.length <= 4 || ipv4(it) }
    }

    /** "1.2.3.4", "1.2.3.0/24", "2001:db8::/32" -> as given; anything else -> null. */
    private fun cidr(s: String): String? {
        val addr = s.substringBefore('/')
        val len = if (s.contains('/')) s.substringAfter('/').toIntOrNull() ?: return null else null
        return when {
            ipv4(addr) -> if (len == null || len in 0..32) s else null
            ipv6(addr) -> if (len == null || len in 0..128) s else null
            else -> null
        }
    }

    /**
     * Config for one "real delay" test (like v2rayN): a SOCKS inbound on
     * 127.0.0.1:[socksPort] and the proxy outbound only, no routing, so it
     * needs no geo files. The app then fetches generate_204 through the port.
     */
    fun forDelay(proxy: JSONObject, socksPort: Int, iface: String = ""): String = JSONObject()
        .put("log", JSONObject().put("loglevel", "none"))
        .put("inbounds", JSONArray().put(JSONObject().put("tag", SOCKS_IN).put("listen", "127.0.0.1").put("port", socksPort)
            .put("protocol", "socks").put("settings", JSONObject().put("auth", "noauth").put("udp", false))))
        .put("outbounds", JSONArray().put(boundTo(JSONObject(proxy.toString()), iface).put("tag", PROXY))
            .put(boundTo(JSONObject().put("tag", DIRECT).put("protocol", "freedom"), iface)))
        .toString()

    /**
     * 0.2.1: a throwaway Xray that only goes straight out of [iface] (SOCKS in,
     * freedom out): X1's own pings while a tunnel is up, so they measure this
     * computer's own way to the server and not the tunnel's.
     */
    fun forDirect(socksPort: Int, iface: String): String = JSONObject()
        .put("log", JSONObject().put("loglevel", "none"))
        .put("inbounds", JSONArray().put(JSONObject().put("tag", SOCKS_IN).put("listen", "127.0.0.1").put("port", socksPort)
            .put("protocol", "socks").put("settings", JSONObject().put("auth", "noauth").put("udp", false))))
        .put("outbounds", JSONArray().put(boundTo(JSONObject().put("tag", DIRECT).put("protocol", "freedom"), iface)))
        .toString()

    /** 0.2.1: [o]'s sockets bound to the adapter [iface] (sockopt.interface, IP_UNICAST_IF on Windows); "" = unchanged. */
    fun boundTo(o: JSONObject, iface: String): JSONObject {
        if (iface.isBlank()) return o
        val st = o.optJSONObject("streamSettings") ?: JSONObject().also { o.put("streamSettings", it) }
        val so = st.optJSONObject("sockopt") ?: JSONObject().also { st.put("sockopt", it) }
        so.put("interface", iface)
        return o
    }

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
     * 0.1.2: the routes Xray puts on the TUN. Besides the default routes, the
     * two halves of each address space: another adapter that routes only
     * 0.0.0.0/1 + 128.0.0.0/1 (a phone-tethering TUN, another VPN) would
     * otherwise win by the longer prefix and take every app past X1. The TUN's
     * metric is 0, so it wins over such routes of the same length.
     */
    val TUN_ROUTES = listOf("0.0.0.0/0", "0.0.0.0/1", "128.0.0.0/1", "::/0", "::/1", "8000::/1")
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
        /**
         * 0.1.2: the interface Xray binds its own sockets to (its alias, as
         * [app.xo.win.NetRoutes] picked it from the routes); "" = Xray's own
         * "auto", which only looks at 0.0.0.0/0 routes.
         */
        val outIface: String = "",
        /** "همیشه از VPN" / "همیشه مستقیم" */
        val overrides: Overrides = Overrides(),
        /** the Iranian resolvers, in order ([localDns]) */
        val localDns: List<String> = IR_FALLBACK_DNS,
        /** learned Iranian sites (exact hostnames, see [LearnedIr]) */
        val learned: List<String> = emptyList(),
        /** a file for Xray's access + DNS log, which the learning reads; null = none */
        val accessLog: String? = null,
        /**
         * Server names (VPN configs' hosts) Xray may have to resolve itself,
         * direct: the running server's, and every other config's so a later
         * in-place switch to them resolves too. IPs are ignored.
         */
        val serverNames: List<String> = emptyList(),
        /** 0.2.8: split tunnel by app (Xray's `process` rule) */
        val split: app.xo.data.Split = app.xo.data.Split(),
    )

    fun full(proxy: JSONObject, iranDirect: Boolean, socksPort: Int, mtu: Int = 1500, geo: Boolean = true, wfp: Boolean = true): String =
        full(proxy, Options(iranDirect = iranDirect, socksPort = socksPort, mtu = mtu, geo = geo, wfp = wfp))

    /** The server names a config would resolve on its own (domains only, normalised). */
    fun serverDomains(names: List<String>): List<String> = names.map { it.trim().trim('[', ']').lowercase().trimEnd('.') }
        .filter { it.isNotEmpty() && !isIpLiteral(it) && host(it) != null }.map { host(it)!! }.distinct()

    /**
     * [proxy] with the server name left as is and resolved by Xray's own DNS
     * (sockopt.domainStrategy), not by Windows: no address is pinned, so a
     * name whose address changes (or that a fake-IP resolver answered) never
     * goes stale. Nothing changes for an IP server.
     */
    fun resolvedByXray(proxy: JSONObject): JSONObject {
        val p = JSONObject(proxy.toString())
        val st = p.optJSONObject("streamSettings") ?: JSONObject().also { p.put("streamSettings", it) }
        val so = st.optJSONObject("sockopt") ?: JSONObject().also { st.put("sockopt", it) }
        if (!so.has("domainStrategy")) so.put("domainStrategy", "UseIPv4")
        return p
    }

    /**
     * The whole Xray config for Windows: a Wintun TUN inbound that takes all
     * IPv4/IPv6 traffic ([TUN_ROUTES]; Xray binds its own sockets to
     * [Options.outIface] so they do not loop back), a local SOCKS inbound
     * (127.0.0.1 only) the app uses for its live ping and exit IP, DNS port 53
     * hijacked into Xray's own DNS, and the routing (Android 0.4.3/0.4.4 design).
     *
     * Routing (first match wins; nothing matched = the first outbound, proxy):
     *  1. TUN port 53 -> Xray's DNS; the app's own SOCKS -> proxy
     *  2. Xray's DNS: the server-name resolvers -> direct, the remote resolvers ->
     *     proxy, the Iranian resolvers -> direct
     *  3. user "always VPN" (domains, IPs) -> proxy
     *  4. user "always direct" (domains, IPs) -> direct
     *  5. [Options.iranDirect]: geoip:ir + geoip:private -> direct; otherwise only private ranges
     *  6. [Options.blockQuic]: UDP 443 to any (resolved) address -> block. It
     *     carries an IP condition, so with IPIfNonMatch it only matches in the
     *     second (resolved) pass, after rule 5 took the Iranian addresses.
     * There is deliberately no catch-all rule: with IPIfNonMatch Xray only resolves a
     * sniffed domain (and so only applies geoip:ir to it) when no rule matched in the
     * first pass, and a "network: tcp,udp" rule would always match there.
     *
     * DNS servers, in order:
     *  - the server's own name ([Options.serverNames]): the network's resolvers, then
     *    [SERVER_DNS], all direct, the last one finalQuery (never the tunnel: it
     *    cannot carry the lookup it needs to come up); fake-IP and filtering answers dropped;
     *  - "always VPN" domains: 1.1.1.1 through the tunnel;
     *  - .ir / geosite:category-ir / "always direct" / learned names: [Options.localDns]
     *    direct (what Iran sees), filtering and fake-IP answers dropped, then the tunnel;
     *  - everything else: 1.1.1.1/8.8.8.8 through the tunnel only.
     *
     * [Options.geo] = false when geoip.dat/geosite.dat are missing: no geo matchers
     * at all, only private CIDRs go direct (plus the user's own lists).
     */
    fun full(proxy: JSONObject, o: Options): String {
        val geo = o.geo
        val sniff = JSONObject().put("enabled", true).put("destOverride", JSONArray(listOf("http", "tls", "quic")))
        // X1's own kill switch (guard) already blocks everything outside the TUN; Xray's "allexceptlan" on top of it
        // stopped TCP through the TUN on the user's PC (0.1.3), so Xray keeps only its DNS/misconfig filters.
        val leaks = WFP_BLOCK
        val inbounds = JSONArray()
            .put(JSONObject().put("tag", TUN_IN).put("protocol", "tun")
                .put("settings", JSONObject().put("name", TUN_NAME).put("mtu", o.mtu).put("userLevel", 8)
                    .put("gateway", JSONArray(listOf(TUN_GATEWAY4, TUN_GATEWAY6)))
                    .put("dns", JSONArray().put(TUN_DNS))
                    .put("autoSystemRoutingTable", JSONArray(TUN_ROUTES))
                    .put("autoOutboundsInterface", o.outIface.ifBlank { "auto" })
                    .apply { if (o.wfp) put("autoSystemWfpBlockLeak", JSONArray(leaks)) })
                .put("sniffing", sniff))
            .put(JSONObject().put("tag", SOCKS_IN).put("listen", "127.0.0.1").put("port", o.socksPort).put("protocol", "socks")
                .put("settings", JSONObject().put("auth", "noauth").put("udp", false).put("userLevel", 8))
                .put("sniffing", sniff))
        // proxy must stay first: it is the default for everything no rule takes
        val outbounds = JSONArray()
            .put(resolvedByXray(proxy).put("tag", PROXY))
            // a domain sent direct is resolved by Xray's DNS (so by the Iranian resolver for .ir)
            .put(JSONObject().put("tag", DIRECT).put("protocol", "freedom")
                .put("streamSettings", JSONObject().put("sockopt", JSONObject().put("domainStrategy", "UseIPv4"))))
            .put(JSONObject().put("tag", BLOCK).put("protocol", "blackhole"))
            .put(JSONObject().put("tag", DNS_OUT).put("protocol", "dns"))

        fun geoOk(m: String) = geo || !(m.startsWith("geoip:") || m.startsWith("geosite:"))
        val ov = o.overrides
        val vpnDomains = ov.alwaysVpn.domains.filter(::geoOk)
        val vpnIps = ov.alwaysVpn.ips.filter(::geoOk)
        val dirDomains = ov.alwaysDirect.domains.filter(::geoOk)
        val dirIps = ov.alwaysDirect.ips.filter(::geoOk)
        val localDns = o.localDns.ifEmpty { IR_FALLBACK_DNS }

        // ---- DNS
        val servers = JSONArray()
        val serverNames = serverDomains(o.serverNames + serverAddress(proxy))
        if (serverNames.isNotEmpty()) {
            val via = (localDns.filter { it !in IR_FALLBACK_DNS } + SERVER_DNS).distinct()
            via.forEachIndexed { i, ip ->
                servers.put(JSONObject().put("address", ip).put("domains", JSONArray(serverNames.map { "full:$it" }))
                    .put("unexpectedIPs", JSONArray(IR_SINKHOLE + FAKE_IP)).put("skipFallback", true)
                    .put("tag", DNS_TAG_SERVER).put("timeoutMs", 3000)
                    .apply { if (i == via.size - 1) put("finalQuery", true) })
            }
        }
        // learned Iranian sites (exact hostnames whose tunnel answer was Iranian), DNS only, never "always VPN"
        val learnedDns = if (o.iranDirect && geo) o.learned.mapNotNull { LearnedIr.candidate(it) }
            .filter { !LearnedIr.inList(it, ov.alwaysVpn) }.distinct().map { "full:$it" } else emptyList()
        val irDnsDomains = ((if (o.iranDirect) (if (geo) IR_DNS_DOMAINS else IR_DNS_DOMAINS_NOGEO) else emptyList()) + dirDomains + learnedDns).distinct()
        if (vpnDomains.isNotEmpty()) {
            // listed before the Iranian resolver, so it wins for e.g. an .ir panel abroad
            servers.put(JSONObject().put("address", REMOTE_DNS[0]).put("domains", JSONArray(vpnDomains)).put("skipFallback", true))
        }
        if (irDnsDomains.isNotEmpty()) {
            for (ip in localDns) {
                servers.put(JSONObject().put("address", ip).put("domains", JSONArray(irDnsDomains))
                    .put("unexpectedIPs", JSONArray(IR_SINKHOLE + FAKE_IP)).put("skipFallback", true)
                    .put("tag", DNS_TAG_IR).put("timeoutMs", 2500))
            }
        }
        for (ip in REMOTE_DNS) servers.put(ip)
        val dns = JSONObject().put("servers", servers).put("queryStrategy", "UseIPv4").put("tag", DNS_TAG_REMOTE)

        // ---- routing
        val rules = JSONArray()
        rules.put(JSONObject().put("inboundTag", JSONArray().put(TUN_IN)).put("port", "53").put("outboundTag", DNS_OUT))
        // the app's own exit-IP check always goes through the server
        rules.put(JSONObject().put("inboundTag", JSONArray().put(SOCKS_IN)).put("outboundTag", PROXY))
        // the server's own name can only be asked outside the tunnel
        if (serverNames.isNotEmpty()) rules.put(JSONObject().put("inboundTag", JSONArray().put(DNS_TAG_SERVER)).put("outboundTag", DIRECT))
        // foreign names are never asked outside the tunnel; Iranian ones are asked locally
        rules.put(JSONObject().put("inboundTag", JSONArray().put(DNS_TAG_REMOTE)).put("outboundTag", PROXY))
        if (irDnsDomains.isNotEmpty()) rules.put(JSONObject().put("inboundTag", JSONArray().put(DNS_TAG_IR)).put("outboundTag", DIRECT))
        // 0.2.8: split tunnel. EXCEPT: these programs go direct, before anything else decides.
        val splitApps = if (o.split.active) o.split.apps.map { app.xo.data.Split.winProcess(it) }.filter { it.isNotEmpty() } else emptyList()
        if (splitApps.isNotEmpty() && o.split.mode == app.xo.data.Split.Mode.EXCEPT)
            rules.put(JSONObject().put("inboundTag", JSONArray().put(TUN_IN)).put("process", JSONArray(splitApps)).put("outboundTag", DIRECT))
        if (vpnDomains.isNotEmpty()) rules.put(JSONObject().put("domain", JSONArray(vpnDomains)).put("outboundTag", PROXY))
        if (vpnIps.isNotEmpty()) rules.put(JSONObject().put("ip", JSONArray(vpnIps)).put("outboundTag", PROXY))
        if (dirDomains.isNotEmpty()) rules.put(JSONObject().put("domain", JSONArray(dirDomains)).put("outboundTag", DIRECT))
        if (dirIps.isNotEmpty()) rules.put(JSONObject().put("ip", JSONArray(dirIps)).put("outboundTag", DIRECT))
        val directIps = when {
            o.iranDirect && geo -> IR_IPS
            geo -> listOf("geoip:private")
            else -> PRIVATE_CIDRS
        }
        rules.put(JSONObject().put("ip", JSONArray(directIps)).put("outboundTag", DIRECT))
        // QUIC through a TCP-based tunnel is often far slower than TCP (and some servers drop UDP): refused, the
        // browser or app falls back to TCP right away. Only what the rules above did not send direct.
        if (o.blockQuic) rules.put(JSONObject().put("network", "udp").put("port", "443")
            .put("ip", JSONArray(listOf("0.0.0.0/0", "::/0"))).put("outboundTag", BLOCK))
        // 0.2.8: split tunnel ONLY: these programs through the server, every other one from the TUN direct.
        // Both carry an IP condition, so (like the QUIC rule) they only decide after the routing above,
        // Iranian sites included, had its say on the resolved address.
        if (splitApps.isNotEmpty() && o.split.mode == app.xo.data.Split.Mode.ONLY) {
            val any = JSONArray(listOf("0.0.0.0/0", "::/0"))
            rules.put(JSONObject().put("inboundTag", JSONArray().put(TUN_IN)).put("process", JSONArray(splitApps)).put("ip", any).put("outboundTag", PROXY))
            rules.put(JSONObject().put("inboundTag", JSONArray().put(TUN_IN)).put("ip", any).put("outboundTag", DIRECT))
        }

        // IPIfNonMatch: a sniffed domain no domain rule takes is resolved (by the DNS above) and matched by IP
        val resolve = o.iranDirect || vpnIps.isNotEmpty() || dirIps.isNotEmpty() || o.blockQuic ||
            (splitApps.isNotEmpty() && o.split.mode == app.xo.data.Split.Mode.ONLY)
        val root = JSONObject()
            .put("log", JSONObject().put("loglevel", "warning").apply {
                // DNS answers for learning go to a private file the app reads and empties
                if (o.accessLog != null) put("access", o.accessLog).put("dnsLog", true) else put("access", "none")
            })
            .put("policy", JSONObject().put("levels", JSONObject().put("8", JSONObject()
                .put("handshake", 4).put("connIdle", 300).put("uplinkOnly", 1).put("downlinkOnly", 1))))
            .put("dns", dns)
            .put("inbounds", inbounds)
            .put("outbounds", outbounds)
            .put("routing", JSONObject().put("domainStrategy", if (resolve) "IPIfNonMatch" else "AsIs").put("rules", rules))
        if (o.apiPort > 0) root.put("api", JSONObject().put("tag", API_TAG).put("listen", "127.0.0.1:${o.apiPort}").put("services", JSONArray().put("HandlerService")))
        return root.toString(2)
    }

    /** A config file for `xray api ado`: just this outbound, tagged "proxy" (resolved by Xray's DNS, like in [full]). */
    fun outboundFile(proxy: JSONObject): String =
        JSONObject().put("outbounds", JSONArray().put(resolvedByXray(proxy).put("tag", PROXY))).toString(2)

    // ---------------------------------------------------------------- server address

    /** The server address of an outbound (vnext/servers/hysteria), or "". */
    fun serverAddress(proxy: JSONObject): String {
        val s = proxy.optJSONObject("settings") ?: return ""
        s.optJSONArray("vnext")?.optJSONObject(0)?.optString("address")?.let { if (it.isNotEmpty()) return it }
        s.optJSONArray("servers")?.optJSONObject(0)?.optString("address")?.let { if (it.isNotEmpty()) return it }
        return s.optString("address")
    }

    fun isIpLiteral(h: String) = isIp(h.trim('[', ']'))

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
