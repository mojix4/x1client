package app.xo.data

import org.json.JSONObject
import java.net.URLDecoder
import java.security.MessageDigest

/** One proxy config line from a subscription or pasted by hand. */
data class Parsed(val name: String, val host: String, val port: Int, val cred: String, val kind: String)

/** A link split into parts, without android.net.Uri (so it is unit-testable). */
data class Url(val scheme: String, val user: String, val host: String, val port: Int, val query: Map<String, String>, val name: String)

object Links {
    /** Subscription bodies are base64 (sometimes plain); returns one link per line. */
    fun splitBody(body: String): List<String> {
        val t = body.trim()
        val text = if (t.contains("://") || t.contains("[Interface]")) t else b64(t) ?: t
        return text.lines().map { it.trim() }.filter { it.contains("://") }
    }

    /** A WireGuard .conf sent as the whole body (some panels do this). */
    fun confInBody(body: String): String? {
        val t = body.trim()
        val text = if (t.contains("[Interface]")) t else b64(t) ?: return null
        return text.takeIf { it.contains("[Interface]") && it.contains("[Peer]") }
    }

    private const val ABC = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    /** Lenient base64 (standard or URL-safe, padding optional). */
    fun b64(s: String): String? {
        val clean = s.trim().replace(Regex("\\s"), "").trimEnd('=').replace('-', '+').replace('_', '/')
        if (clean.isEmpty() || clean.any { ABC.indexOf(it) < 0 }) return null
        val out = java.io.ByteArrayOutputStream()
        var buf = 0; var bits = 0
        for (ch in clean) {
            buf = (buf shl 6) or ABC.indexOf(ch); bits += 6
            if (bits >= 8) { bits -= 8; out.write((buf shr bits) and 0xff) }
        }
        val r = String(out.toByteArray(), Charsets.UTF_8)
        return if (r.contains('\uFFFD')) null else r
    }

    fun dec(s: String): String = try { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") } catch (_: Exception) { s }

    fun split(link: String): Url? {
        val i = link.indexOf("://")
        if (i <= 0) return null
        val scheme = link.substring(0, i).lowercase()
        var rest = link.substring(i + 3)
        val name = rest.substringAfter('#', "").let { dec(it) }
        rest = rest.substringBefore('#')
        val qs = rest.substringAfter('?', "")
        rest = rest.substringBefore('?').trimEnd('/')
        val auth = rest.substringBefore('/')
        val user = if (auth.contains('@')) dec(auth.substringBeforeLast('@')) else ""
        val hp = auth.substringAfterLast('@')
        val host: String; val port: Int
        if (hp.startsWith("[")) {
            host = hp.substringAfter('[').substringBefore(']')
            port = hp.substringAfter("]:", "").toIntOrNull() ?: 0
        } else if (hp.count { it == ':' } == 1) {
            host = hp.substringBefore(':'); port = hp.substringAfter(':').toIntOrNull() ?: 0
        } else {
            host = hp; port = 0
        }
        val q = LinkedHashMap<String, String>()
        if (qs.isNotEmpty()) for (kv in qs.split('&')) {
            if (kv.isEmpty()) continue
            q[dec(kv.substringBefore('=')).lowercase()] = dec(kv.substringAfter('=', ""))
        }
        return Url(scheme, user, host, port, q, name)
    }

    fun isWg(link: String) = link.substringBefore("://").lowercase().let { it == "wireguard" || it == "wg" }

    fun parse(link: String): Parsed? = try {
        val scheme = link.substringBefore("://").lowercase()
        when (scheme) {
            "vmess" -> {
                val j = JSONObject(b64(link.substringAfter("://").substringBefore('#')) ?: return null)
                Parsed(j.optString("ps").ifBlank { j.optString("add") }, j.optString("add"),
                    j.optString("port").toIntOrNull() ?: 443, j.optString("id"), "VMess")
            }
            "ss" -> parseSS(link)
            "vless", "trojan", "hysteria2", "hy2", "tuic" -> {
                val u = split(link) ?: return null
                val kind = when (scheme) { "vless" -> "VLESS"; "trojan" -> "Trojan"; "tuic" -> "TUIC"; else -> "Hysteria2" }
                if (u.host.isEmpty()) null
                else Parsed(u.name.ifBlank { u.host }, u.host, if (u.port > 0) u.port else 443,
                    if (scheme == "tuic") u.user.substringBefore(':') else u.user, kind)
            }
            else -> null
        }
    } catch (_: Exception) {
        null
    }

    private fun parseSS(link: String): Parsed? {
        var rest = link.substringAfter("://")
        val name = dec(rest.substringAfter("#", "")).trim()
        rest = rest.substringBefore("#").substringBefore("?").trimEnd('/')
        val userHost: String = if (rest.contains("@")) rest else b64(rest) ?: return null
        var user = dec(userHost.substringBeforeLast("@"))
        if (!user.contains(":")) user = b64(user) ?: user
        val hp = userHost.substringAfterLast("@")
        val host = hp.substringBeforeLast(":").trim('[', ']')
        val port = hp.substringAfterLast(":").toIntOrNull() ?: 443
        return Parsed(name.ifBlank { host }, host, port, user.substringAfter(":"), "Shadowsocks")
    }

    /** wireguard:// or wg:// link -> (name, .conf text). Accepts the usual key spellings. */
    fun wgConf(link: String): Pair<String, String>? {
        val u = split(link) ?: return null
        fun q(vararg k: String) = k.firstNotNullOfOrNull { u.query[it]?.takeIf { v -> v.isNotBlank() } }
        val priv = u.user.ifBlank { q("privatekey", "private_key", "secretkey") ?: "" }
        val pub = q("publickey", "public_key", "peer_public_key", "pk") ?: ""
        if (priv.isEmpty() || pub.isEmpty() || u.host.isEmpty()) return null
        val host = if (u.host.contains(':')) "[${u.host}]" else u.host
        val port = if (u.port > 0) u.port else 51820
        val addr = q("address", "ip", "addresses", "local_address") ?: "10.0.0.2/32"
        val mtu = q("mtu") ?: "1420"
        val psk = q("presharedkey", "preshared_key", "psk")
        val allowed = q("allowedips", "allowed_ips") ?: "0.0.0.0/0, ::/0"
        val name = u.name.ifBlank { "WireGuard" }
        val lines = mutableListOf("[Interface]", "PrivateKey = $priv", "Address = $addr", "DNS = 1.1.1.1, 8.8.8.8", "MTU = $mtu", "", "[Peer]", "PublicKey = $pub")
        if (psk != null) lines += "PresharedKey = $psk"
        lines += listOf("AllowedIPs = $allowed", "Endpoint = $host:$port", "PersistentKeepalive = 25", "")
        return name to lines.joinToString("\n")
    }

    /** "Endpoint" of a .conf, for display and ping. */
    fun wgEndpoint(conf: String): String =
        conf.lines().firstOrNull { it.trim().startsWith("Endpoint", true) }?.substringAfter("=")?.trim() ?: ""

    private fun sha10(s: String): String {
        val h = MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
        return h.copyOf(10).joinToString("") { "%02x".format(it) }
    }

    /** Activation key of a subscription (matches sniKey in XRay One). */
    fun subKey(subUrl: String): String? {
        val path = subUrl.trim().substringAfter("://").substringAfter('/', "").substringBefore('?').substringBefore('#').trimEnd('/')
        val tok = path.substringAfterLast('/').takeIf { it.length >= 8 } ?: return null
        return sha10("xo-sni:$tok")
    }

    /** Activation key of one config's own secret (matches sniCredKey). */
    fun credKey(cred: String): String = sha10("xo-sni:cred:$cred")
}
