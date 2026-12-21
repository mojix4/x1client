package app.xo.win

import app.xo.xray.XrayConfig

/**
 * 0.1.2: which network interface Xray's own sockets go out of (its
 * autoOutboundsInterface), picked the way Windows itself would route to the
 * internet: the route to a public address with the longest prefix, then the
 * lowest metric (route + interface), with X1's own TUN left out. Unlike
 * Xray's "auto", which only looks at 0.0.0.0/0 routes and always prefers
 * Wi-Fi, this also works when the only way out is an adapter with split
 * routes (0.0.0.0/1 + 128.0.0.0/1: phone-tethering TUNs, other VPNs) and does
 * not pick a Wi-Fi that has a default route but loses to another adapter.
 *
 * Nothing here knows any program by name: the decision is made from the
 * routing table, interface state and Windows' own connectivity check (NCSI).
 * [parse] and [choose] are pure (unit-tested); [snapshot] asks Windows.
 */
object NetRoutes {
    data class Route(val ifIndex: Int, val prefix: String, val nextHop: String, val metric: Int) {
        val bits: Int get() = prefix.substringAfter('/', "32").toIntOrNull() ?: 32
    }

    data class Iface(
        val index: Int,
        val alias: String,
        val metric: Int = 0,
        /** Get-NetIPInterface ConnectionState */
        val connected: Boolean = true,
        /** Get-NetAdapter Status == Up (null: not listed there) */
        val up: Boolean? = null,
        val desc: String = "",
        /** NCSI IPv4Connectivity: "Internet", "LocalNetwork", "NoTraffic", or "" */
        val connectivity: String = "",
        val dns: List<String> = emptyList(),
        val addrs: List<String> = emptyList(),
    )

    data class Snapshot(val ifaces: Map<Int, Iface>, val routes: List<Route>)

    data class Choice(
        val iface: Iface,
        val route: Route,
        /** why this one, for the timeline and the report */
        val why: String,
    ) {
        val alias get() = iface.alias
    }

    /** The address the "route to the internet" is looked up for. */
    const val TARGET = "1.1.1.1"

    /**
     * Lines from [SCRIPT]: tab-separated, first field the kind:
     * I index alias metric state · N index status description · R index prefix nexthop metric ·
     * C index connectivity · D index dns1,dns2 · A index address
     */
    fun parse(text: String): Snapshot {
        val ifs = LinkedHashMap<Int, Iface>()
        val routes = ArrayList<Route>()
        fun get(i: Int) = ifs.getOrPut(i) { Iface(i, "") }
        for (raw in text.lineSequence()) {
            val f = raw.trimEnd('\r').split('\t')
            if (f.size < 3) continue
            val idx = f[1].trim().toIntOrNull() ?: continue
            when (f[0].trim()) {
                "I" -> ifs[idx] = get(idx).copy(alias = f[2].trim(), metric = f.getOrNull(3)?.trim()?.toIntOrNull() ?: 0,
                    connected = f.getOrNull(4)?.trim()?.let { it.isEmpty() || it.equals("Connected", true) } ?: true)
                "N" -> ifs[idx] = get(idx).copy(up = f[2].trim().equals("Up", true), desc = f.getOrNull(3)?.trim().orEmpty())
                "R" -> {
                    val p = f[2].trim(); val m = f.getOrNull(4)?.trim()?.toIntOrNull() ?: 0
                    if (p.contains('/') && v4(p.substringBefore('/')) != null) routes += Route(idx, p, f.getOrNull(3)?.trim().orEmpty(), m)
                }
                "C" -> ifs[idx] = get(idx).copy(connectivity = f[2].trim())
                "D" -> ifs[idx] = get(idx).copy(dns = f[2].split(',').map { it.trim() }.filter { v4(it) != null })
                "A" -> f[2].trim().takeIf { v4(it) != null }?.let { a -> ifs[idx] = get(idx).let { it.copy(addrs = it.addrs + a) } }
            }
        }
        return Snapshot(ifs, routes)
    }

    /** X1's own adapter (its name, or an address in its /30). */
    fun isOurTun(i: Iface) = i.alias.equals(XrayConfig.TUN_NAME, true) || i.addrs.any { it.startsWith("172.19.0.") && inPrefix(it, XrayConfig.TUN_NET4) }

    /** Why [i] cannot carry Xray's traffic, or null when it can. */
    fun unfit(i: Iface): String? = when {
        isOurTun(i) -> "X1's own TUN"
        i.alias.contains("Loopback", true) || i.addrs.any { it.startsWith("127.") } -> "loopback"
        i.up == false -> "adapter not up"
        !i.connected -> "disconnected"
        i.addrs.none { !it.startsWith("169.254.") } -> "no usable IPv4 address"
        else -> null
    }

    /**
     * The interface for Xray's sockets. Among the interfaces fit to carry
     * traffic, each one's best route to [target] (longest prefix, then lowest
     * route + interface metric); then the longest prefix wins, then an
     * interface Windows sees internet on (NCSI), then the lowest metric.
     * [current] is kept while it is still fit and no other interface has a
     * longer route (no flapping between equal ones). [avoid]: interfaces that
     * just failed (the server went silent through them); used only when
     * nothing else is left. Null when no interface routes to the internet.
     */
    fun choose(s: Snapshot, current: String = "", avoid: Set<String> = emptySet(), target: String = TARGET): Choice? {
        data class C(val i: Iface, val r: Route, val total: Int)
        val cands = s.ifaces.values.filter { unfit(it) == null }.mapNotNull { i ->
            s.routes.filter { it.ifIndex == i.index && inPrefix(target, it.prefix) }
                .minWithOrNull(compareByDescending<Route> { it.bits }.thenBy { it.metric })
                ?.let { C(i, it, it.metric + i.metric) }
        }
        if (cands.isEmpty()) return null
        val order = compareByDescending<C> { it.r.bits }.thenByDescending { it.i.connectivity.equals("Internet", true) }.thenBy { it.total }.thenBy { it.i.index }
        val usable = cands.filter { it.i.alias !in avoid }.ifEmpty { cands }
        val best = usable.minWithOrNull(order)!!
        val cur = usable.firstOrNull { current.isNotEmpty() && it.i.alias == current }
        val pick = if (cur != null && cur.r.bits >= best.r.bits) cur else best
        val others = cands.filter { it !== pick }.sortedWith(order).joinToString("; ") { "${it.i.alias} ${it.r.prefix} metric ${it.total}" }
        val why = buildString {
            append("${pick.i.alias}: route ${pick.r.prefix} via ${pick.r.nextHop.ifEmpty { "on-link" }}, metric ${pick.total}")
            if (pick.i.connectivity.isNotEmpty()) append(", NCSI ${pick.i.connectivity}")
            append(if (pick === cur) " (kept: still the way out)" else " (best route to the internet)")
            if (avoid.isNotEmpty() && avoid.any { a -> cands.any { it.i.alias == a } }) append("; avoided ${avoid.joinToString(",")}")
            if (others.isNotEmpty()) append("; others: $others")
        }
        return Choice(pick.i, pick.r, why)
    }

    /** A route with no gateway (on-link): what a TUN or another VPN adapter has. */
    fun onLink(r: Route) = r.nextHop.isBlank() || r.nextHop == "0.0.0.0"

    /**
     * 0.2.7: another program's tunnel (v2rayN's TUN, any VPN) is the way to
     * the internet now: the chosen route has no gateway and is not X1's own.
     * Null when the way out is a real adapter (or X1's own TUN).
     */
    fun foreignTunnel(s: Snapshot): Choice? = choose(s)?.takeIf { !isOurTun(it.iface) && onLink(it.route) }

    /** 0.2.7: the best adapter with a gateway route to the internet (Wi-Fi, Ethernet), ignoring on-link tunnels. */
    fun physical(s: Snapshot, current: String = ""): Choice? = choose(s.copy(routes = s.routes.filter { !onLink(it) }), current)

    /** Adapters other than X1's TUN that route only half the address space (0.0.0.0/1, 128.0.0.0/1): for the report. */
    fun splitRouteAdapters(s: Snapshot): List<String> = s.ifaces.values.filter { !isOurTun(it) }.mapNotNull { i ->
        val halves = s.routes.filter { it.ifIndex == i.index && it.bits == 1 }.map { it.prefix }
        if (halves.isEmpty()) null else "${i.alias} (${halves.joinToString(", ")}${if (s.routes.none { it.ifIndex == i.index && it.bits == 0 }) ", no 0.0.0.0/0" else ""})"
    }

    /** A short route table for the report: every route of length 0/1 and the interface it is on. */
    fun summary(s: Snapshot): String = s.routes.filter { it.bits <= 1 }.sortedWith(compareBy({ it.bits }, { it.metric }))
        .joinToString("\n") { r -> val i = s.ifaces[r.ifIndex]; "  ${r.prefix.padEnd(14)} ${(i?.alias ?: "#${r.ifIndex}").padEnd(22)} via ${r.nextHop.ifEmpty { "-" }.padEnd(15)} metric ${r.metric}+${i?.metric ?: 0}${if (i != null && isOurTun(i)) " (X1)" else ""}" }
        .ifEmpty { "  (no default or split routes)" }

    // ---------------------------------------------------------------- Windows

    /** Interfaces, IPv4 routes (not host routes), NCSI connectivity, DNS servers, addresses. */
    val SCRIPT = """
        ${'$'}ErrorActionPreference='SilentlyContinue'
        foreach(${'$'}i in Get-NetIPInterface -AddressFamily IPv4){ "I`t" + ${'$'}i.ifIndex + "`t" + ${'$'}i.InterfaceAlias + "`t" + ${'$'}i.InterfaceMetric + "`t" + ${'$'}i.ConnectionState }
        foreach(${'$'}a in Get-NetAdapter -IncludeHidden){ "N`t" + ${'$'}a.ifIndex + "`t" + ${'$'}a.Status + "`t" + ${'$'}a.InterfaceDescription }
        foreach(${'$'}r in Get-NetRoute -AddressFamily IPv4 -PolicyStore ActiveStore){ if(${'$'}r.DestinationPrefix -notlike '*/32'){ "R`t" + ${'$'}r.ifIndex + "`t" + ${'$'}r.DestinationPrefix + "`t" + ${'$'}r.NextHop + "`t" + ${'$'}r.RouteMetric } }
        foreach(${'$'}p in Get-NetConnectionProfile){ "C`t" + ${'$'}p.InterfaceIndex + "`t" + ${'$'}p.IPv4Connectivity }
        foreach(${'$'}d in Get-DnsClientServerAddress -AddressFamily IPv4){ "D`t" + ${'$'}d.InterfaceIndex + "`t" + (${'$'}d.ServerAddresses -join ',') }
        foreach(${'$'}x in Get-NetIPAddress -AddressFamily IPv4){ "A`t" + ${'$'}x.ifIndex + "`t" + ${'$'}x.IPAddress }
    """.trimIndent()

    /** What Windows has now, or null when it could not be read (not Windows, PowerShell failed). */
    fun snapshot(): Snapshot? {
        if (!Paths.isWindows) return null
        val r = Shell.ps(SCRIPT, 20_000)
        val s = parse(r.out)
        return if (s.ifaces.isEmpty()) null else s
    }

    // ---------------------------------------------------------------- IPv4 helpers

    fun v4(ip: String): Long? {
        val p = ip.trim().split('.')
        if (p.size != 4) return null
        var v = 0L
        for (o in p) {
            if (o.isEmpty() || o.length > 3 || !o.all { it.isDigit() }) return null
            val n = o.toInt(); if (n > 255) return null
            v = (v shl 8) or n.toLong()
        }
        return v
    }

    fun inPrefix(ip: String, prefix: String): Boolean {
        val a = v4(ip) ?: return false
        val base = v4(prefix.substringBefore('/')) ?: return false
        val bits = prefix.substringAfter('/', "32").toIntOrNull()?.takeIf { it in 0..32 } ?: return false
        val mask = if (bits == 0) 0L else (0xFFFFFFFFL shl (32 - bits)) and 0xFFFFFFFFL
        return (a and mask) == (base and mask)
    }
}
