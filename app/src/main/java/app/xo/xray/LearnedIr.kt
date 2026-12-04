package app.xo.xray

/** One learned Iranian site: a full hostname, when it was learned, when the Iranian resolver last answered for it. */
data class LearnedSite(val host: String, val learnedAt: Long, val usedAt: Long)

/**
 * 0.4.4 "learned Iranian sites". Names outside .ir / geosite:category-ir are
 * resolved only through the tunnel. When such a name's tunnel answer is
 * Iranian (every A record inside geoip:ir), the exact hostname is remembered
 * and, from the next connect, asked from the Iranian resolver instead, so it
 * gets the address Iran sees and goes direct.
 *
 * Privacy rules (DNS leaks):
 *  - a name is learned only from an answer that came THROUGH THE TUNNEL
 *    (the remote resolvers); nothing is ever sent to the Iranian resolver to test it;
 *  - "always VPN" names are never learned (and dropped if they were);
 *  - the exact hostname is learned ("full:"), never its parent domain: a
 *    sibling (other.example.com) was never seen and must not leak to the
 *    Iranian resolver, and shared hosts (*.github.io, CDN names) would mix
 *    unrelated sites;
 *  - entries expire [TTL_MS] after they were learned (they are learned again
 *    only if the tunnel still says Iranian); at most [MAX], least recently used out;
 *  - the Iranian resolver answering a learned name with a foreign address or
 *    Iran's filtering page (10.10.34.x), or the tunnel answering it with a
 *    foreign address (after the Iranian answer was dropped), forgets it.
 *
 * Answers are read from Xray's DNS log ("dnsLog" in the access log file),
 * whose lines look like:
 *   2026/12/04 12:47:38.383190 UDP:1.1.1.1:53 got answer: digikala.com. -> [185.188.105.12, 185.188.104.12] 11.7ms
 */
object LearnedIr {
    const val MAX = 2000
    const val TTL_MS = 30L * 24 * 3600 * 1000
    val SINKHOLE = IpSet.parse(XrayConfig.IR_SINKHOLE)
    private val PRIVATE = IpSet.parse(XrayConfig.PRIVATE_CIDRS.filter { !it.contains(':') })

    data class Answer(val server: String, val name: String, val ips: List<String>)

    private val LINE = Regex("""(\S+) (?:got answer:|cache HIT:|cache OPTIMISTE:) (\S+) -> \[([^\]]*)]""")
    private val SERVER_IP = Regex("""(\d{1,3}(?:\.\d{1,3}){3})""")

    /** One DNS log line -> (resolver IP, name, IPv4 answers), or null for any other line. */
    fun parse(line: String): Answer? {
        val m = LINE.find(line) ?: return null
        val server = SERVER_IP.find(m.groupValues[1])?.value ?: return null
        val name = m.groupValues[2].lowercase().trimEnd('.')
        val ips = m.groupValues[3].split(',').map { it.trim() }.filter { IpSet.v4(it) != null }
        return Answer(server, name, ips)
    }

    /** A hostname that may be learned at all, normalised; null for .ir, IPs, local or single-label names. */
    fun candidate(name: String): String? {
        val h = name.lowercase().trim().trimEnd('.')
        if (h.length !in 4..253 || !h.contains('.')) return null
        if (IpSet.v4(h) != null || h.contains(':')) return null
        if (h == "ir" || h.endsWith(".ir") || h.endsWith(".arpa")) return null
        if (!XrayConfig.isPublic(h)) return null
        if (!h.split('.').all { it.isNotEmpty() && it.length <= 63 && it.all { c -> c.isLetterOrDigit() || c == '-' || c == '_' } }) return null
        return h
    }

    /** True when an Xray domain matcher (domain:, full:, keyword:, regexp:) covers [host]. geosite: cannot be checked here. */
    fun matches(host: String, matcher: String): Boolean {
        val m = matcher.lowercase()
        return when {
            m.startsWith("full:") -> host == m.removePrefix("full:")
            m.startsWith("domain:") -> m.removePrefix("domain:").let { host == it || host.endsWith(".$it") }
            m.startsWith("keyword:") -> host.contains(m.removePrefix("keyword:"))
            m.startsWith("regexp:") -> try { Regex(matcher.substring(7)).containsMatchIn(host) } catch (_: Exception) { false }
            else -> false
        }
    }

    fun inList(host: String, list: XrayConfig.UserList) = list.domains.any { matches(host, it) }

    class Ctx(
        /** the resolvers that are asked through the tunnel */
        val remote: Set<String>,
        /** the Iranian (local) resolvers */
        val iran: Set<String>,
        val ir: IpSet,
        val overrides: XrayConfig.Overrides = XrayConfig.Overrides(),
    ) {
        fun iranian(ip: String) = ir.contains(ip) && !PRIVATE.contains(ip) && !SINKHOLE.contains(ip)
    }

    /** The list after a batch of DNS answers. Returns the same instance when nothing changed. */
    fun observe(list: List<LearnedSite>, answers: List<Answer>, ctx: Ctx, now: Long): List<LearnedSite> {
        val map = LinkedHashMap<String, LearnedSite>(); list.forEach { map[it.host] = it }
        var changed = false
        for (a in answers) {
            val host = candidate(a.name) ?: continue
            val known = map[host]
            if (inList(host, ctx.overrides.alwaysVpn)) {
                if (known != null) { map.remove(host); changed = true }
                continue
            }
            when (a.server) {
                in ctx.remote -> {
                    if (a.ips.isEmpty()) continue
                    val allIr = a.ips.all { ctx.iranian(it) }
                    if (known == null) {
                        if (allIr && !inList(host, ctx.overrides.alwaysDirect)) { map[host] = LearnedSite(host, now, now); changed = true }
                    } else if (!allIr) {
                        // the Iranian answer was dropped (filtering page) and abroad it is not Iranian: forget it
                        map.remove(host); changed = true
                    }
                }
                in ctx.iran -> {
                    if (known == null || a.ips.isEmpty()) continue
                    if (a.ips.any { SINKHOLE.contains(it) || !ctx.iranian(it) }) { map.remove(host); changed = true }
                    else if (now - known.usedAt > 60_000) { map[host] = known.copy(usedAt = now); changed = true }
                }
            }
        }
        if (!changed) return list
        return prune(map.values.toList(), now)
    }

    /** Drops expired entries and keeps the [max] most recently used. */
    fun prune(list: List<LearnedSite>, now: Long, max: Int = MAX): List<LearnedSite> {
        val live = list.filter { now - it.learnedAt in 0 until TTL_MS }
        val kept = if (live.size <= max) live else live.sortedByDescending { it.usedAt }.take(max).toSet().let { k -> live.filter { it in k } }
        return if (kept.size == list.size) list else kept
    }

    /** 0.4.5: the list as JSON, for handing it between the ":vpn" process and the UI. */
    fun toJson(list: List<LearnedSite>): String = org.json.JSONArray(list.map {
        org.json.JSONObject().put("h", it.host).put("t", it.learnedAt).put("u", it.usedAt)
    }).toString()

    /** The other way; null when [s] is not a list (a half-written or foreign file). */
    fun fromJson(s: String?): List<LearnedSite>? = try {
        val a = org.json.JSONArray(s ?: "")
        (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            o.optString("h").takeIf { it.isNotEmpty() }?.let { LearnedSite(it, o.optLong("t"), o.optLong("u", o.optLong("t"))) }
        }
    } catch (_: Exception) {
        null
    }

    /** The hostnames to give the Iranian resolver on connect: live, not "always VPN". */
    fun forConfig(list: List<LearnedSite>, now: Long, overrides: XrayConfig.Overrides): List<String> =
        prune(list, now).map { it.host }.filter { candidate(it) != null && !inList(it, overrides.alwaysVpn) }.distinct()
}
