package app.xo.win

import app.xo.xray.XrayConfig
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * The "گزارش / لاگ" report the user can send: versions, the VPN state and
 * timeline, Xray's last log lines, the running config with secrets hidden,
 * Windows' adapters/routes/DNS/NRPT, and a leak check (exit IP through the
 * VPN, the DNS resolver the internet sees, IPv6). No passwords, user ids or
 * keys: XrayConfig.redact hides them.
 */
object Diag {
    /** Gathers the report (blocking, ~10-30 s), saves it under %APPDATA%\X1, returns it and the file. */
    fun collect(): Pair<String, File?> {
        val b = StringBuilder()
        fun section(t: String) { b.append("\n===== ").append(t).append(" =====\n") }
        val xs = XrayWin.status.value
        b.append("X1 Windows ${Version.NAME} report · ").append(LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME)).append('\n')
        b.append("OS: ${System.getProperty("os.name")} ${System.getProperty("os.version")} ${System.getProperty("os.arch")} · Java ${System.getProperty("java.version")}\n")
        b.append("admin: ${Elevation.isAdmin} · core: ${safe { XrayWin.version() }}\n")
        if (Paths.isWindows) b.append(safe { Shell.ps("(Get-CimInstance Win32_OperatingSystem | % { \$_.Caption + ' ' + \$_.Version + ' build ' + \$_.BuildNumber })", 15_000).out.trim() }).append('\n')

        section("VPN")
        b.append("on=${xs.on} starting=${xs.starting} blocked=${xs.blocked} killSwitch=${xs.killSwitch} (helper active=${KillSwitch.active}${if (KillSwitch.lastError.isNotEmpty()) ", last error: " + KillSwitch.lastError else ""})\n")
        b.append("config: ${xs.cfgName} · server ${xs.server} · iranDirect=${xs.iranDirect} · socks ${xs.socksPort}\n")
        b.append("settings: kill_switch=${Prefs.app.getBoolean("kill_switch", true)} block_quic=${Prefs.app.getBoolean("block_quic", true)} iran_direct=${Prefs.app.getBoolean("iran_direct", true)}\n")
        if (xs.note.isNotEmpty()) b.append("note: ${xs.note}\n")
        if (KillSwitch.lastCommand.isNotEmpty()) b.append("kill switch rules: ${KillSwitch.lastCommand.substringAfter("|").replace(Regex("exe=[^|]*"), "exe=xray.exe")}\n")
        b.append("kill switch: ${when { KillSwitch.active && (xs.on) -> "ON (VPN up)"; KillSwitch.active -> "ON, VPN down: internet blocked"; xs.on -> "off (setting or failed)"; else -> "off" }} · static WFP filters, removed by turning the VPN off or a Windows restart\n")
        b.append(safe { app.xo.data.Store(Paths.data).state.value.let { "overrides: alwaysVpn ${it.alwaysVpn.lines().count { l -> l.isNotBlank() }} lines, alwaysDirect ${it.alwaysDirect.lines().count { l -> l.isNotBlank() }} lines · learnIr=${it.learnIr} learned=${it.learnedIr.size}" } }).append('\n')

        section("Outbound interface (Xray's own connections)")
        b.append("in use: ${xs.outIface.ifEmpty { if (xs.on) "auto (Xray's pick)" else "-" }}\n")
        b.append("why: ${XrayWin.lastIfaceWhy.ifEmpty { "(not picked yet)" }}\n")
        val snap = try { NetRoutes.snapshot() } catch (_: Throwable) { null }
        if (snap != null) {
            val now = NetRoutes.choose(snap, current = xs.outIface)
            b.append("pick now: ${now?.why ?: "no interface routes to the internet"}\n")
            b.append("interfaces left out: " + snap.ifaces.values.mapNotNull { i -> NetRoutes.unfit(i)?.let { "${i.alias.ifEmpty { "#" + i.index }} ($it)" } }.joinToString("; ").ifEmpty { "none" } + "\n")
            val split = NetRoutes.splitRouteAdapters(snap)
            b.append("other adapters with split routes (0/1, 128/1): ${split.joinToString("; ").ifEmpty { "none" }}\n")
            b.append("default/split routes (X1 must win: its /1 routes at metric 0):\n").append(NetRoutes.summary(snap)).append('\n')
            b.append("DNS servers of the way out: ${now?.iface?.dns?.joinToString(",")?.ifEmpty { "none" } ?: "-"} -> Iranian resolvers used: ${app.xo.xray.XrayConfig.localDns(now?.iface?.dns.orEmpty()).joinToString(",")}\n")
        } else b.append("route table not readable\n")
        val ds = DnsMode.status.value
        b.append("DNS tab: on=${ds.on} entry=${ds.entry} tcp=${ds.tcp} · DNS backup pending=${safe { DnsMode.guard.hasBackup().toString() }}\n")
        if (ds.note.isNotEmpty()) b.append("DNS tab note: ${ds.note.replace("\n", " | ")}\n")
        DnsMode.guard.badBackup?.let { b.append("DNS backup was unreadable, kept as: $it\n") }

        section("Timeline")
        b.append(Timeline.text().ifEmpty { "(empty)" }).append('\n')

        section("Leak check")
        b.append(if (xs.on) leakCheck(xs.socksPort) else "VPN is off: skipped (it would show your real IP)\n")

        section("Xray log (last lines, loglevel warning, no access log)")
        b.append(XrayWin.log().lines().takeLast(150).joinToString("\n").ifBlank { "(empty)" }).append('\n')

        section("Xray config (secrets hidden)")
        b.append(safe { if (XrayWin.runConfig.exists()) XrayConfig.redact(XrayWin.runConfig.readText()) else "(none)" }).append('\n')

        if (Paths.isWindows) {
            section("Windows network")
            b.append(safe { Shell.ps(NET_SCRIPT, 60_000).out.trim() }).append('\n')
        }
        val text = b.toString()
        val file = try {
            File(Paths.data, "x1-report-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".txt").apply { writeText(text) }
        } catch (_: Exception) { null }
        return text to file
    }

    /**
     * Through the system path (what every app uses: the TUN): the exit IPv4
     * and its country, the resolver the internet sees for Windows' DNS
     * queries, and whether IPv6 gets out at all (it should not, or only from
     * the server). Compared with the exit through Xray's SOCKS port.
     */
    fun leakCheck(socksPort: Int): String {
        val b = StringBuilder()
        val sys = get("https://api.ipify.org")
        val socks = if (socksPort > 0) safe { kotlinx.coroutines.runBlocking { app.xo.data.Geo.viaSocks(socksPort) }?.let { "${it.ip} ${it.country}" } ?: "-" } else "-"
        b.append("exit IPv4 (system path / TUN): ${sys ?: "no answer"}\n")
        b.append("exit via Xray SOCKS: $socks\n")
        if (sys != null && socks.startsWith(sys)) b.append("  OK: same exit as the server\n")
        else if (sys != null && socks != "-") b.append("  CHECK: the system path exits elsewhere than Xray\n")
        val edns = get("https://edns.ip-api.com/json")
        b.append("DNS resolver seen by the internet: ${edns?.let { try { JSONObject(it).optJSONObject("dns")?.let { d -> d.optString("ip") + " " + d.optString("geo") } } catch (_: Exception) { null } } ?: edns ?: "no answer"}\n")
        val v6 = get("https://api6.ipify.org", 6000)
        b.append("IPv6 out: ${v6 ?: "none (blocked or no IPv6) - good"}\n")
        // DNS straight to the real networks' resolvers, as any app could try: must not get out (kill switch / Xray's filters)
        val outside = safe {
            val snap = NetRoutes.snapshot()
            val ips = snap?.ifaces?.values?.filter { !NetRoutes.isOurTun(it) }?.flatMap { it.dns }?.distinct().orEmpty().take(4)
            if (ips.isEmpty()) "no resolvers on other adapters" else ips.joinToString("; ") { ip ->
                val r = app.xo.dns.DnsWire.udp(ip, app.xo.dns.DnsWire.queryA("www.example.com"), 2500)
                "$ip " + if (r == null) "blocked (good)" else "ANSWERED: DNS LEAK outside the VPN"
            }
        }
        b.append("DNS to the network's own resolvers, bypassing the TUN: $outside\n")
        b.append("TCP to 1.1.1.1:443 (goes into the TUN): ${safe { java.net.Socket().use { s -> val t = System.currentTimeMillis(); s.connect(java.net.InetSocketAddress("1.1.1.1", 443), 5000); "connected in ${System.currentTimeMillis() - t} ms from ${s.localAddress.hostAddress}" } }}\n")
        val pub = safe { if (app.xo.dns.DnsWire.udp("9.9.9.9", app.xo.dns.DnsWire.queryA("www.example.com"), 2500) == null) "no answer" else "answered (through the TUN, which is fine)" }
        b.append("DNS to 9.9.9.9 (goes into the TUN): $pub\n")
        b.append("AAAA for google.com (expected none, Xray's DNS asks IPv4 only): ${safe { InetAddress.getAllByName("www.google.com").filter { it.address.size == 16 }.joinToString { it.hostAddress }.ifEmpty { "none" } }}\n")
        b.append("WebRTC: browser-side; Chrome/Edge/Firefox can reveal local addresses to sites. With the TUN + kill switch the public one is the server's. Check browserleaks.com/webrtc if needed.\n")
        return b.toString()
    }

    private fun get(url: String, timeout: Int = 8000): String? = try {
        val c = URL(url).openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
        c.connectTimeout = timeout; c.readTimeout = timeout
        c.setRequestProperty("User-Agent", "X1")
        val t = c.inputStream.bufferedReader().use { it.readText() }.trim()
        c.disconnect(); t.take(500)
    } catch (_: Exception) { null }

    private inline fun safe(f: () -> String): String = try { f() } catch (e: Throwable) { "(${e.javaClass.simpleName}: ${e.message})" }

    /** Adapters, metrics, routes, DNS servers, NRPT, IPv6 default routes, LLMNR/SMHNR policy, our filters. */
    private val NET_SCRIPT = """
        ${'$'}ErrorActionPreference='Continue'
        'Adapters:'; Get-NetAdapter | Sort-Object ifIndex | Format-Table -AutoSize ifIndex,Name,InterfaceDescription,Status,LinkSpeed | Out-String -Width 200
        'IP interfaces (metric, weak host):'; Get-NetIPInterface | Where-Object ConnectionState -eq 'Connected' | Format-Table -AutoSize ifIndex,InterfaceAlias,AddressFamily,InterfaceMetric,NlMtu,WeakHostSend,WeakHostReceive,Forwarding | Out-String -Width 200
        'Addresses:'; Get-NetIPAddress | Where-Object { ${'$'}_.PrefixOrigin -ne 'WellKnown' } | Format-Table -AutoSize ifIndex,InterfaceAlias,IPAddress,PrefixLength | Out-String -Width 200
        'Default routes:'; Get-NetRoute -DestinationPrefix '0.0.0.0/0','::/0','0.0.0.0/1','128.0.0.0/1' -ErrorAction SilentlyContinue | Format-Table -AutoSize ifIndex,InterfaceAlias,DestinationPrefix,NextHop,RouteMetric,ifMetric | Out-String -Width 200
        'route print -4 (excerpt):'; (route print -4 | Select-Object -First 45) -join "`n"
        'DNS servers:'; Get-DnsClientServerAddress | Where-Object { ${'$'}_.ServerAddresses } | Format-Table -AutoSize InterfaceIndex,InterfaceAlias,AddressFamily,ServerAddresses | Out-String -Width 200
        'NRPT rules:'; Get-DnsClientNrptRule | Format-Table -AutoSize Name,Namespace,NameServers,Comment | Out-String -Width 200
        'DNS policy (EnableMulticast=LLMNR, DisableSmartNameResolution):'; Get-ItemProperty 'HKLM:\SOFTWARE\Policies\Microsoft\Windows NT\DNSClient' -ErrorAction SilentlyContinue | Select-Object EnableMulticast,DisableSmartNameResolution,DisableParallelAandAAAA | Format-List | Out-String
        'IPv6 DisabledComponents:'; (Get-ItemProperty 'HKLM:\SYSTEM\CurrentControlSet\Services\Tcpip6\Parameters' -ErrorAction SilentlyContinue).DisabledComponents
        'NetBIOS over TCP/IP (0 default, 1 on, 2 off):'; Get-CimInstance Win32_NetworkAdapterConfiguration -Filter 'IPEnabled=true' | Format-Table -AutoSize Index,Description,TcpipNetbiosOptions | Out-String -Width 200
        'WFP filters of X1/Xray:'; try { ${'$'}f = Join-Path ${'$'}env:TEMP 'x1-wfp.xml'; netsh wfp show filters file="${'$'}f" | Out-Null; ([xml](Get-Content ${'$'}f -Raw)).wfpdiag.filters.item | Where-Object { ${'$'}_.displayData.name -match 'X1|Xray' } | Group-Object { ${'$'}_.displayData.name } | Format-Table -AutoSize Count,Name | Out-String -Width 200; Remove-Item ${'$'}f -ErrorAction SilentlyContinue } catch { ${'$'}_.Exception.Message }
        'Recent WFP drops (newest last; which filter blocked what):'; try { ${'$'}f = Join-Path ${'$'}env:TEMP 'x1-wfp2.xml'; ${'$'}e = Join-Path ${'$'}env:TEMP 'x1-wfpev.xml'; netsh wfp show filters file="${'$'}f" | Out-Null; netsh wfp show netevents file="${'$'}e" | Out-Null; ${'$'}names = @{}; foreach (${'$'}i in ([xml](Get-Content ${'$'}f -Raw)).wfpdiag.filters.item) { ${'$'}names[[string]${'$'}i.filterId] = [string]${'$'}i.displayData.name }; ${'$'}ev = ([xml](Get-Content ${'$'}e -Raw)).wfpdiag.events.item | Where-Object { ${'$'}_.type -match 'DROP' } | Select-Object -Last 25; foreach (${'$'}x in ${'$'}ev) { ${'$'}h = ${'$'}x.header; ${'$'}fid = [string]${'$'}x.classifyDrop.filterId; ${'$'}app = ''; try { ${'$'}app = [IO.Path]::GetFileName(([Text.Encoding]::Unicode.GetString([Convert]::FromBase64String([string]${'$'}h.appId.data))).TrimEnd([char]0)) } catch { ${'$'}app = [string]${'$'}h.appId.asString }; '{0} {1} {2}:{3} -> {4}:{5} {6} filter {7} {8}' -f ${'$'}h.timeStamp, ${'$'}h.ipProtocol, ${'$'}h.localAddrV4, ${'$'}h.localPort, ${'$'}h.remoteAddrV4, ${'$'}h.remotePort, ${'$'}app, ${'$'}fid, ${'$'}names[${'$'}fid] }; Remove-Item ${'$'}f,${'$'}e -ErrorAction SilentlyContinue } catch { ${'$'}_.Exception.Message }
        'Other VPN / TUN adapters:'; Get-NetAdapter | Where-Object { ${'$'}_.InterfaceDescription -match 'TAP|TUN|Wintun|WireGuard|VPN' } | Format-Table -AutoSize Name,InterfaceDescription,Status | Out-String -Width 200
    """.trimIndent()
}
