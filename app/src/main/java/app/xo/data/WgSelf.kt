package app.xo.data

/**
 * 0.5.0: X1 itself stays outside its own WireGuard tunnel (like the Xray
 * VPN, which leaves X1 out too), so pings to configs and tunnels measure the
 * phone's own way to the server, not the tunnel's. Only the tunnel that runs
 * is changed; the saved .conf stays as it is. A file that lists
 * IncludedApplications already leaves X1 out. Pure Kotlin, so it is unit-tested.
 */
object WgSelf {
    fun exclude(conf: String, pkg: String): String {
        val lines = conf.lines()
        fun key(l: String) = l.substringBefore('#').substringBefore('=').trim().lowercase()
        var section = ""
        var at = -1
        for ((i, l) in lines.withIndex()) {
            val t = l.substringBefore('#').trim()
            if (t.startsWith("[")) { section = t.lowercase(); continue }
            if (section != "[interface]" || !t.contains('=')) continue
            when (key(t)) {
                "includedapplications" -> return conf
                "excludedapplications" -> {
                    val have = t.substringAfter('=').split(',').map { it.trim() }.filter { it.isNotEmpty() }
                    if (pkg in have) return conf
                    return lines.toMutableList().also { it[i] = "ExcludedApplications = " + (have + pkg).joinToString(", ") }.joinToString("\n")
                }
            }
        }
        section = ""
        for ((i, l) in lines.withIndex()) {
            val t = l.substringBefore('#').trim()
            if (t.startsWith("[")) {
                if (section == "[interface]") break
                section = t.lowercase()
                if (section == "[interface]") at = i + 1
                continue
            }
            if (section == "[interface]" && t.isNotEmpty()) at = i + 1
        }
        if (at < 0) return conf
        return lines.toMutableList().also { it.add(at, "ExcludedApplications = $pkg") }.joinToString("\n")
    }
}
