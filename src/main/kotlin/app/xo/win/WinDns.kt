package app.xo.win

import org.json.JSONArray

/** [DnsSystem] on Windows: Get-NetAdapter + the registry for reading, netsh for IPv4 DNS, PowerShell for NRPT. */
class WinDns : DnsSystem {
    override fun adapters(): List<AdapterDns> {
        val r = Shell.ps(
            """
            ${'$'}out = @()
            foreach (${'$'}a in @(Get-NetAdapter -ErrorAction SilentlyContinue)) {
              ${'$'}g = [string]${'$'}a.InterfaceGuid
              ${'$'}n4 = (Get-ItemProperty -LiteralPath "HKLM:\SYSTEM\CurrentControlSet\Services\Tcpip\Parameters\Interfaces\${'$'}g" -ErrorAction SilentlyContinue).NameServer
              ${'$'}n6 = (Get-ItemProperty -LiteralPath "HKLM:\SYSTEM\CurrentControlSet\Services\Tcpip6\Parameters\Interfaces\${'$'}g" -ErrorAction SilentlyContinue).NameServer
              ${'$'}gw = @(Get-NetRoute -InterfaceIndex ${'$'}a.ifIndex -ErrorAction SilentlyContinue | Where-Object { ${'$'}_.DestinationPrefix -eq '0.0.0.0/0' -or ${'$'}_.DestinationPrefix -eq '::/0' }).Count -gt 0
              ${'$'}out += [pscustomobject]@{ index = [int]${'$'}a.ifIndex; alias = [string]${'$'}a.Name; guid = ${'$'}g; desc = [string]${'$'}a.InterfaceDescription; up = (${'$'}a.Status -eq 'Up'); v4 = [string]${'$'}n4; v6 = [string]${'$'}n6; gw = ${'$'}gw }
            }
            ConvertTo-Json -InputObject @(${'$'}out) -Compress -Depth 3
            """.trimIndent(), 45_000
        )
        return parseAdapters(r.out)
    }

    override fun setV4(index: Int, servers: List<String>?): Boolean {
        val i = index.toString()
        if (servers.isNullOrEmpty()) return netsh("interface", "ipv4", "set", "dnsservers", "name=$i", "source=dhcp")
        if (!netsh("interface", "ipv4", "set", "dnsservers", "name=$i", "source=static", "address=${servers[0]}", "register=primary", "validate=no")) return false
        servers.drop(1).forEachIndexed { k, s -> netsh("interface", "ipv4", "add", "dnsservers", "name=$i", "address=$s", "index=${k + 2}", "validate=no") }
        return true
    }

    private fun netsh(vararg a: String) = Shell.run(listOf("netsh") + a, 20_000).ok

    override fun addNrpt(server: String): Boolean =
        Shell.ps("Add-DnsClientNrptRule -Namespace '.' -NameServers ${Shell.psq(server)} -Comment '$NRPT' -ErrorAction Stop | Out-Null").ok

    override fun removeNrpt(): Boolean = Shell.ps(
        "Get-DnsClientNrptRule -ErrorAction SilentlyContinue | Where-Object { \$_.Comment -eq '$NRPT' } | ForEach-Object { Remove-DnsClientNrptRule -Name \$_.Name -Force -ErrorAction Stop }"
    ).ok

    override fun flush() {
        Shell.run(listOf("ipconfig", "/flushdns"), 15_000)
    }

    override fun armBootRestore(): Boolean {
        val cmd = BootTask.command() ?: return false
        return Shell.run(listOf("schtasks", "/Create", "/F", "/TN", BootTask.NAME, "/SC", "ONSTART", "/DELAY", "0000:20",
            "/RU", "SYSTEM", "/RL", "HIGHEST", "/TR", cmd), 20_000).ok
    }

    override fun disarmBootRestore() {
        Shell.run(listOf("schtasks", "/Delete", "/F", "/TN", BootTask.NAME), 20_000)
    }

    companion object {
        const val NRPT = "X1-DNS"

        fun parseAdapters(out: String): List<AdapterDns> {
            val t = out.trim()
            val start = t.indexOf('[')
            if (start < 0) return emptyList()
            val arr = try { JSONArray(t.substring(start)) } catch (_: Exception) { return emptyList() }
            return (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.map { o ->
                AdapterDns(
                    o.optInt("index"), o.optString("alias"), o.optString("guid"), o.optString("desc"),
                    up = o.optBoolean("up"), gateway = o.optBoolean("gw"),
                    v4 = DnsGuard.servers(o.optString("v4")), v6 = DnsGuard.servers(o.optString("v6")),
                )
            }
        }
    }
}

/** The boot task that runs "X1 --restore-dns" as SYSTEM if a DNS backup is still on disk. */
object BootTask {
    const val NAME = "X1 DNS restore"
    const val ARG = "--restore-dns"

    /** The task's command line (schtasks allows at most 261 characters), or null when there is no short launcher. */
    fun command(): String? {
        val exe = System.getProperty("jpackage.app-path")?.takeIf { it.endsWith(".exe", true) }
            ?: System.getProperty("x1.launcher")
            ?: return null
        val c = "\"$exe\" $ARG"
        return c.takeIf { it.length <= 261 }
    }
}
