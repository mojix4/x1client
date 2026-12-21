package app.xo.data

/**
 * 0.4.9 (issue #1, finding 5): a WireGuard .conf is applied as it is, so one
 * that does not send everything through the tunnel, or sets no DNS, leaks
 * while the tab shows "up". Pure Kotlin, so it is unit-tested.
 */
object WgCheck {
    data class Report(val v4: Boolean, val v6: Boolean, val dns: Boolean) {
        val ok: Boolean get() = v4 && v6 && dns

        /** One line for the tunnel card, or null when the file is fine. */
        fun warning(): String? {
            if (ok) return null
            val parts = buildList {
                if (!v4) add("همه‌ی ترافیک IPv4 از تونل نمی‌رود")
                if (!v6) add("ترافیک IPv6 بیرون از تونل می‌رود")
                if (!dns) add("DNS تونل تعیین نشده و DNS شبکه استفاده می‌شود")
            }
            return "نشت ممکن: " + parts.joinToString("، ")
        }
    }

    private fun lines(conf: String) = conf.lines().map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }

    private fun keyOf(line: String) = line.substringBefore('=').trim().lowercase()
    private fun valuesOf(line: String) = line.substringAfter('=', "").split(',').map { it.trim() }.filter { it.isNotEmpty() }

    fun check(conf: String): Report {
        var section = ""
        val allowed = mutableListOf<String>()
        var dns = false
        for (l in lines(conf)) {
            if (l.startsWith("[")) { section = l.lowercase(); continue }
            if (!l.contains('=')) continue
            when {
                section == "[peer]" && keyOf(l) == "allowedips" -> allowed += valuesOf(l).map { it.lowercase() }
                section == "[interface]" && keyOf(l) == "dns" -> if (valuesOf(l).isNotEmpty()) dns = true
            }
        }
        val v4 = "0.0.0.0/0" in allowed || ("0.0.0.0/1" in allowed && "128.0.0.0/1" in allowed)
        val v6 = "::/0" in allowed || ("::/1" in allowed && "8000::/1" in allowed)
        return Report(v4, v6, dns)
    }

    /**
     * The one-tap fix: adds 0.0.0.0/0 and ::/0 to the first peer's AllowedIPs
     * and DNS = 1.1.1.1 to [Interface] when they are missing. A server without
     * IPv6 then simply drops IPv6 inside the tunnel instead of letting it out.
     */
    fun fix(conf: String): String {
        val r = check(conf)
        if (r.ok) return conf
        val out = mutableListOf<String>()
        var section = ""
        var peerFixed = false
        var dnsAdded = r.dns
        val src = conf.lines()
        for ((i, raw) in src.withIndex()) {
            val l = raw.substringBefore('#').trim()
            if (l.startsWith("[")) {
                // leaving [Interface] without a DNS line: add one at its end
                if (section == "[interface]" && !dnsAdded) { insertBeforeBlank(out, "DNS = 1.1.1.1"); dnsAdded = true }
                section = l.lowercase()
                out += raw
                continue
            }
            if (section == "[peer]" && !peerFixed && l.contains('=') && keyOf(l) == "allowedips") {
                val have = valuesOf(l)
                val add = buildList {
                    if (!r.v4) add("0.0.0.0/0")
                    if (!r.v6) add("::/0")
                }
                out += "AllowedIPs = " + (have + add).joinToString(", ")
                peerFixed = true
                continue
            }
            out += raw
            if (i == src.lastIndex && section == "[interface]" && !dnsAdded) { out += "DNS = 1.1.1.1"; dnsAdded = true }
        }
        if (!peerFixed && (!r.v4 || !r.v6)) {
            // a peer with no AllowedIPs line: give the first one a full tunnel
            val at = out.indexOfFirst { it.trim().lowercase() == "[peer]" }
            if (at >= 0) out.add(at + 1, "AllowedIPs = 0.0.0.0/0, ::/0")
        }
        return out.joinToString("\n")
    }

    private fun insertBeforeBlank(out: MutableList<String>, line: String) {
        var at = out.size
        while (at > 0 && out[at - 1].isBlank()) at--
        out.add(at, line)
    }
}
