package app.xo.win

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** A Windows network stack in memory: adapters with their IPv4 DNS, the NRPT rule, the boot task. */
private class FakeDns(vararg a: AdapterDns) : DnsSystem {
    val adapters = a.associateBy { it.guid }.toMutableMap()
    var nrpt: String? = null
    var task = false
    var flushes = 0
    val failSet = mutableSetOf<Int>()
    var failNrptRemove = false
    /** called before each change, to check the backup is already on disk */
    var beforeChange: () -> Unit = {}
    val log = mutableListOf<String>()

    override fun adapters() = adapters.values.sortedBy { it.index }
    override fun setV4(index: Int, servers: List<String>?): Boolean {
        beforeChange()
        log += "set $index $servers"
        if (index in failSet) return false
        val k = adapters.values.firstOrNull { it.index == index }?.guid ?: return false
        adapters[k] = adapters[k]!!.copy(v4 = servers)
        return true
    }
    /** how many addNrpt calls fail before one works */
    var nrptFails = 0
    var nrptCalls = 0
    var bootOk = true
    override fun addNrpt(server: String): Boolean { beforeChange(); nrptCalls++; if (nrptFails-- > 0) return false; nrpt = server; return true }
    override fun removeNrpt(): Boolean { if (failNrptRemove) return false; nrpt = null; return true }
    override fun flush() { flushes++ }
    override fun armBootRestore(): Boolean { task = bootOk; return bootOk }
    override fun disarmBootRestore() { task = false }
    fun v4(guid: String) = adapters[guid]!!.v4
}

class DnsGuardTest {
    private fun tmp(): File = Files.createTempDirectory("x1dns").toFile().resolve("dns-backup.json")
    private val wifi = AdapterDns(12, "Wi-Fi", "{A}", "Intel Wireless", v4 = null)                       // DHCP
    private val eth = AdapterDns(7, "Ethernet", "{B}", "Realtek", v4 = listOf("10.0.0.53", "1.1.1.1"))     // static
    private val down = AdapterDns(9, "Ethernet 2", "{C}", "USB", up = false, v4 = null)
    private val noGw = AdapterDns(15, "vEthernet", "{D}", "Hyper-V", gateway = false, v4 = null)
    private val wintun = AdapterDns(30, "X1", "{E}", "Wintun Userspace Tunnel", v4 = null)

    @Test fun appliesToActiveAdaptersOnlyAndRestoresExactly() {
        val sys = FakeDns(wifi, eth, down, noGw, wintun)
        val f = tmp()
        val g = DnsGuard(f, sys)
        val r = g.apply("203.0.113.5")
        assertEquals(listOf("Ethernet", "Wi-Fi"), r.changed.map { it.alias })
        assertEquals(listOf("203.0.113.5"), sys.v4("{A}"))
        assertEquals(listOf("203.0.113.5"), sys.v4("{B}"))
        assertNull(sys.v4("{C}")); assertNull(sys.v4("{D}")); assertNull(sys.v4("{E}"))
        assertEquals("203.0.113.5", sys.nrpt)
        assertTrue(sys.task); assertTrue(f.exists()); assertTrue(g.active)

        assertTrue(g.restore())
        assertNull(sys.v4("{A}"))                                   // back to DHCP
        assertEquals(listOf("10.0.0.53", "1.1.1.1"), sys.v4("{B}")) // back to its own static list
        assertNull(sys.nrpt)
        assertFalse(sys.task); assertFalse(f.exists()); assertFalse(g.active)
        assertTrue(sys.flushes >= 2)
    }

    @Test fun backupIsOnDiskBeforeAnyChange() {
        val f = tmp()
        val sys = FakeDns(wifi, eth)
        sys.beforeChange = { assertTrue("backup must exist before DNS is touched", f.exists()) }
        DnsGuard(f, sys).apply("203.0.113.5")
        val b = DnsGuard.decode(f.readText())
        assertEquals(setOf("{A}", "{B}"), b.adapters.map { it.guid }.toSet())
        assertNull(b.adapters.first { it.guid == "{A}" }.v4)
        assertEquals(listOf("10.0.0.53", "1.1.1.1"), b.adapters.first { it.guid == "{B}" }.v4)
    }

    @Test fun crashLeavesBackupAndNextStartRestores() {
        val f = tmp()
        val sys = FakeDns(wifi, eth)
        DnsGuard(f, sys).apply("203.0.113.5")
        // the process dies here; a new X1 (or the boot task) starts with a fresh guard
        val next = DnsGuard(f, sys)
        assertTrue(next.hasBackup()); assertFalse(next.active)
        assertTrue(next.restore())
        assertNull(sys.v4("{A}")); assertEquals(listOf("10.0.0.53", "1.1.1.1"), sys.v4("{B}"))
        assertFalse(f.exists())
    }

    @Test fun failedRestoreKeepsBackupAndNeverSnapshotsTheEntry() {
        val f = tmp()
        val sys = FakeDns(wifi, eth)
        DnsGuard(f, sys).apply("203.0.113.5")
        sys.failSet += 7 // Ethernet cannot be changed back right now
        val next = DnsGuard(f, sys)
        assertFalse(next.restore())
        assertTrue(f.exists())
        // connecting again must keep the ORIGINAL settings, not the entry Ethernet still has
        sys.failSet.clear()
        next.apply("198.51.100.7")
        val b = DnsGuard.decode(f.readText())
        assertEquals(listOf("10.0.0.53", "1.1.1.1"), b.adapters.first { it.guid == "{B}" }.v4)
        assertNull(b.adapters.first { it.guid == "{A}" }.v4)
        assertTrue(next.restore())
        assertEquals(listOf("10.0.0.53", "1.1.1.1"), sys.v4("{B}"))
        assertNull(sys.v4("{A}"))
    }

    @Test fun switchingEntryInOneSessionKeepsOriginals() {
        val f = tmp()
        val sys = FakeDns(wifi, eth)
        val g = DnsGuard(f, sys)
        g.apply("203.0.113.5")
        g.apply("127.0.0.1") // TCP mode: X1's own forwarder
        assertEquals(listOf("127.0.0.1"), sys.v4("{A}"))
        assertEquals("127.0.0.1", sys.nrpt)
        g.restore()
        assertNull(sys.v4("{A}")); assertEquals(listOf("10.0.0.53", "1.1.1.1"), sys.v4("{B}"))
    }

    @Test fun newAdapterAfterNetworkChangeIsAddedAndRestored() {
        val f = tmp()
        val sys = FakeDns(wifi)
        val g = DnsGuard(f, sys)
        g.apply("203.0.113.5")
        sys.adapters["{B}"] = eth // cable plugged in, with its own static DNS
        sys.adapters["{A}"] = sys.adapters["{A}"]!!.copy(v4 = null) // someone reset Wi-Fi
        assertEquals(2, g.refresh("203.0.113.5"))
        assertEquals(listOf("203.0.113.5"), sys.v4("{B}"))
        assertEquals(listOf("203.0.113.5"), sys.v4("{A}"))
        g.restore()
        assertEquals(listOf("10.0.0.53", "1.1.1.1"), sys.v4("{B}"))
        assertNull(sys.v4("{A}"))
    }

    @Test fun restoreMatchesByGuidWhenIndexChanged() {
        val f = tmp()
        val sys = FakeDns(wifi, eth)
        DnsGuard(f, sys).apply("203.0.113.5")
        // after a reboot Windows gave Ethernet another index
        sys.adapters["{B}"] = sys.adapters["{B}"]!!.copy(index = 21)
        assertTrue(DnsGuard(f, sys).restore())
        assertEquals(listOf("10.0.0.53", "1.1.1.1"), sys.v4("{B}"))
        assertTrue(sys.log.contains("set 21 [10.0.0.53, 1.1.1.1]"))
    }

    @Test fun removedAdapterDoesNotBlockRestore() {
        val f = tmp()
        val sys = FakeDns(wifi, eth)
        DnsGuard(f, sys).apply("203.0.113.5")
        sys.adapters.remove("{B}") // USB adapter unplugged
        assertTrue(DnsGuard(f, sys).restore())
        assertFalse(f.exists())
    }

    @Test fun nrptThatCannotBeRemovedKeepsBackup() {
        val f = tmp()
        val sys = FakeDns(wifi)
        DnsGuard(f, sys).apply("203.0.113.5")
        sys.failNrptRemove = true
        assertFalse(DnsGuard(f, sys).restore())
        assertTrue(f.exists())
    }

    @Test fun noAdapterChangedMeansErrorAndNothingLeftBehind() {
        val f = tmp()
        val sys = FakeDns(wifi)
        sys.failSet += 12
        try { DnsGuard(f, sys).apply("203.0.113.5"); fail() } catch (_: IllegalStateException) {}
        assertFalse(f.exists()); assertNull(sys.nrpt); assertFalse(sys.task)
    }

    @Test fun noGatewayAnywhereFallsBackToAllUpAdapters() {
        val sys = FakeDns(wifi.copy(gateway = false), wintun)
        val r = DnsGuard(tmp(), sys).apply("203.0.113.5")
        assertEquals(listOf("Wi-Fi"), r.changed.map { it.alias })
    }

    @Test fun unreadableBackupIsKeptAside() {
        val f = tmp(); f.parentFile.mkdirs(); f.writeText("{not json")
        val sys = FakeDns(wifi)
        val g = DnsGuard(f, sys)
        assertTrue(g.restore())
        assertFalse(f.exists())
        val bad = File(f.path + ".bad")
        assertTrue("a damaged backup is kept, never deleted", bad.exists())
        assertEquals("{not json", bad.readText())
        assertEquals(bad.path, g.badBackup)
    }

    @Test fun nrptIsTriedTwice() {
        val sys = FakeDns(wifi); sys.nrptFails = 1
        val r = DnsGuard(tmp(), sys).apply("203.0.113.5")
        assertTrue(r.nrpt); assertEquals(2, sys.nrptCalls); assertTrue(r.warnings().isEmpty())
    }

    @Test fun nrptFailureIsAWarning() {
        val sys = FakeDns(wifi); sys.nrptFails = 5
        val r = DnsGuard(tmp(), sys).apply("203.0.113.5")
        assertFalse(r.nrpt); assertEquals(1, r.warnings().size)
        assertEquals(listOf("203.0.113.5"), sys.v4("{A}")) // DNS itself still changed
    }

    @Test fun bootTaskFailureIsAWarning() {
        val sys = FakeDns(wifi); sys.bootOk = false
        val r = DnsGuard(tmp(), sys).apply("203.0.113.5")
        assertFalse(r.boot); assertEquals(1, r.warnings().size)
    }

    @Test fun encodingRoundTrip() {
        val b = DnsBackup("203.0.113.5", listOf(wifi, eth.copy(alias = "اترنت", v6 = listOf("2001:db8::53"))), true, 42L)
        val d = DnsGuard.decode(DnsGuard.encode(b))
        assertEquals("203.0.113.5", d.server); assertEquals(42L, d.time); assertTrue(d.nrpt)
        assertNull(d.adapters[0].v4)
        assertEquals("اترنت", d.adapters[1].alias)
        assertEquals(listOf("10.0.0.53", "1.1.1.1"), d.adapters[1].v4)
        assertEquals(listOf("2001:db8::53"), d.adapters[1].v6)
    }

    @Test fun registryNameServerValues() {
        assertNull(DnsGuard.servers(""))
        assertNull(DnsGuard.servers(null))
        assertEquals(listOf("1.1.1.1", "8.8.8.8"), DnsGuard.servers("1.1.1.1,8.8.8.8"))
        assertEquals(listOf("1.1.1.1", "8.8.8.8"), DnsGuard.servers("1.1.1.1 8.8.8.8"))
    }

    @Test fun parsesPowerShellAdapterJson() {
        val out = "\uFEFF[{\"index\":12,\"alias\":\"Wi-Fi\",\"guid\":\"{A1}\",\"desc\":\"Intel\",\"up\":true,\"v4\":\"\",\"v6\":\"\",\"gw\":true}," +
            "{\"index\":7,\"alias\":\"اترنت\",\"guid\":\"{B2}\",\"desc\":\"Realtek\",\"up\":false,\"v4\":\"10.0.0.53,1.1.1.1\",\"v6\":\"\",\"gw\":false}]\r\n"
        val a = WinDns.parseAdapters(out)
        assertEquals(2, a.size)
        assertEquals(AdapterDns(12, "Wi-Fi", "{A1}", "Intel", up = true, gateway = true, v4 = null, v6 = null), a[0])
        assertEquals("اترنت", a[1].alias); assertFalse(a[1].up); assertEquals(listOf("10.0.0.53", "1.1.1.1"), a[1].v4)
        assertEquals(emptyList<AdapterDns>(), WinDns.parseAdapters("Get-NetAdapter : not recognized"))
    }
}
