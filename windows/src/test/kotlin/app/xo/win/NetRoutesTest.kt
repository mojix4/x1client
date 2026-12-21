package app.xo.win

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

/** 0.1.2: the outbound interface is picked from the routing table (pure parts). */
class NetRoutesTest {
    private val T = "\t"
    private fun snap(vararg lines: String) = NetRoutes.parse(lines.joinToString("\n") { it.replace("|", T) })

    // Wi-Fi with a default route, Ethernet unplugged, loopback
    private val wifi = arrayOf(
        "I|1|Loopback Pseudo-Interface 1|75|Connected", "A|1|127.0.0.1",
        "I|12|Wi-Fi|35|Connected", "N|12|Up|Intel(R) Wi-Fi 6 AX201", "A|12|192.168.1.20", "D|12|192.168.1.1", "C|12|Internet",
        "R|12|0.0.0.0/0|192.168.1.1|0", "R|12|192.168.1.0/24|0.0.0.0|256",
        "I|7|Ethernet|25|Disconnected", "N|7|Disconnected|Realtek", "A|7|169.254.3.4",
        "R|1|127.0.0.0/8|0.0.0.0|256",
    )
    // a phone-tethering TUN with only the two /1 routes and a virtual DNS (no default route anywhere else)
    private val polnet = arrayOf(
        "I|23|PolNet|1|Connected", "N|23|Up|Wintun Userspace Tunnel", "A|23|10.0.0.33", "D|23|10.0.0.1",
        "R|23|0.0.0.0/1|10.0.0.1|1", "R|23|128.0.0.0/1|10.0.0.1|1", "R|23|10.0.0.0/24|0.0.0.0|256",
    )
    // X1's own TUN, up while reconnecting
    private val x1 = arrayOf(
        "I|30|X1|0|Connected", "N|30|Up|Wintun Userspace Tunnel", "A|30|172.19.0.1", "D|30|172.19.0.2",
        "R|30|0.0.0.0/0|0.0.0.0|0", "R|30|0.0.0.0/1|0.0.0.0|0", "R|30|128.0.0.0/1|0.0.0.0|0",
    )

    @Test fun parsesThePowerShellLines() {
        val s = snap(*wifi, "garbage line", "R|12|not-a-prefix|x|1", "R|xx|0.0.0.0/0|1.1.1.1|0")
        val w = s.ifaces[12]!!
        assertEquals("Wi-Fi", w.alias); assertEquals(35, w.metric); assertEquals(true, w.up)
        assertEquals(listOf("192.168.1.1"), w.dns); assertEquals(listOf("192.168.1.20"), w.addrs); assertEquals("Internet", w.connectivity)
        assertEquals(false, s.ifaces[7]!!.connected)
        assertEquals(3, s.routes.size)
        assertEquals(1, NetRoutes.Route(1, "0.0.0.0/1", "", 0).bits)
    }

    @Test fun plainWifi() {
        val c = NetRoutes.choose(snap(*wifi))!!
        assertEquals("Wi-Fi", c.alias); assertEquals("0.0.0.0/0", c.route.prefix)
        assertTrue(c.why.contains("Wi-Fi") && c.why.contains("0.0.0.0/0"))
    }

    @Test fun splitRoutesOnlyStillHaveAWayOut() {
        // Xray's "auto" finds nothing here (no 0.0.0.0/0 route at all)
        val c = NetRoutes.choose(snap(*polnet))!!
        assertEquals("PolNet", c.alias); assertEquals("0.0.0.0/1", c.route.prefix)
        assertEquals(listOf("10.0.0.1"), c.iface.dns)
    }

    @Test fun theLongerPrefixWinsAsInWindows() {
        // Wi-Fi still has a default route (maybe without internet), the tethering TUN's /1 is what Windows uses
        val s = snap(*wifi, *polnet)
        assertEquals("PolNet", NetRoutes.choose(s)!!.alias)
        assertEquals(listOf("PolNet (0.0.0.0/1, 128.0.0.0/1, no 0.0.0.0/0)"), NetRoutes.splitRouteAdapters(s))
        // 1.1.1.1 is in 0.0.0.0/1; an address in the other half goes the same way
        assertEquals("128.0.0.0/1", NetRoutes.choose(s, target = "185.1.2.3")!!.route.prefix)
    }

    @Test fun x1sOwnTunIsNeverTheWayOut() {
        val s = snap(*x1, *wifi)
        assertEquals("Wi-Fi", NetRoutes.choose(s)!!.alias)
        assertEquals("X1's own TUN", NetRoutes.unfit(s.ifaces[30]!!))
        // its split routes are not "another adapter's"
        assertTrue(NetRoutes.splitRouteAdapters(s).isEmpty())
        assertNull(NetRoutes.choose(snap(*x1)))
        // even renamed: known by its address
        assertNull(NetRoutes.choose(snap(*x1.map { it.replace("|X1|", "|Tunnel|") }.toTypedArray())))
        assertTrue(NetRoutes.summary(s).contains("(X1)"))
    }

    @Test fun downDisconnectedAndApipaInterfacesAreSkipped() {
        val s = snap(*wifi, "R|7|0.0.0.0/0|192.168.0.1|0")
        assertEquals("Wi-Fi", NetRoutes.choose(s)!!.alias) // Ethernet has a lower metric but is down
        val apipa = snap("I|5|USB|10|Connected", "N|5|Up|RNDIS", "A|5|169.254.9.9", "R|5|0.0.0.0/0|0.0.0.0|0")
        assertNull(NetRoutes.choose(apipa))
        assertEquals("no usable IPv4 address", NetRoutes.unfit(apipa.ifaces[5]!!))
    }

    @Test fun usbTetheringAndPdaNetLikeAdapters() {
        // two default routes: the lower metric wins, as in Windows; NCSI "Internet" breaks a tie of equal prefixes first
        val s = snap(*wifi.map { it.replace("|Internet", "|LocalNetwork") }.toTypedArray(),
            "I|40|Ethernet 3|25|Connected", "N|40|Up|Remote NDIS based Internet Sharing Device", "A|40|192.168.42.100", "D|40|192.168.42.129",
            "C|40|Internet", "R|40|0.0.0.0/0|192.168.42.129|0")
        assertEquals("Ethernet 3", NetRoutes.choose(s)!!.alias)
        val both = snap(*wifi, "I|40|Ethernet 3|5|Connected", "N|40|Up|RNDIS", "A|40|192.168.42.100", "C|40|Internet", "R|40|0.0.0.0/0|192.168.42.129|0")
        assertEquals("Ethernet 3", NetRoutes.choose(both)!!.alias) // 0+5 < 0+35
    }

    @Test fun keepsTheCurrentOneUnlessALongerRouteAppears() {
        val s = snap(*wifi, "I|40|Ethernet 3|5|Connected", "N|40|Up|RNDIS", "A|40|192.168.42.100", "C|40|Internet", "R|40|0.0.0.0/0|192.168.42.129|0")
        // Wi-Fi in use: an equal-prefix interface with a better metric does not make Xray restart
        val kept = NetRoutes.choose(s, current = "Wi-Fi")!!
        assertEquals("Wi-Fi", kept.alias); assertTrue(kept.why.contains("kept"))
        // a tethering TUN with /1 routes comes up: that is where Windows sends traffic now
        assertEquals("PolNet", NetRoutes.choose(snap(*wifi, *polnet), current = "Wi-Fi")!!.alias)
        // the current one went away
        assertEquals("PolNet", NetRoutes.choose(snap(*polnet), current = "Wi-Fi")!!.alias)
    }

    @Test fun avoidsAnInterfaceTheServerWentSilentThrough() {
        val s = snap(*wifi, *polnet)
        val c = NetRoutes.choose(s, current = "PolNet", avoid = setOf("PolNet"))!!
        assertEquals("Wi-Fi", c.alias); assertTrue(c.why.contains("avoided PolNet"))
        // nothing else left: it is still used
        assertEquals("PolNet", NetRoutes.choose(snap(*polnet), current = "PolNet", avoid = setOf("PolNet"))!!.alias)
    }

    @Test fun prefixMath() {
        assertTrue(NetRoutes.inPrefix("1.1.1.1", "0.0.0.0/1")); assertFalse(NetRoutes.inPrefix("1.1.1.1", "128.0.0.0/1"))
        assertTrue(NetRoutes.inPrefix("200.1.1.1", "128.0.0.0/1")); assertTrue(NetRoutes.inPrefix("8.8.8.8", "0.0.0.0/0"))
        assertTrue(NetRoutes.inPrefix("172.19.0.2", "172.19.0.0/30")); assertFalse(NetRoutes.inPrefix("172.19.0.5", "172.19.0.0/30"))
        assertFalse(NetRoutes.inPrefix("x", "0.0.0.0/0")); assertFalse(NetRoutes.inPrefix("1.1.1.1", "0.0.0.0/33"))
    }

    @Test fun foreignTunnelAndPhysical() {
        val wifi = NetRoutes.Iface(5, "Wi-Fi", metric = 35, up = true, connectivity = "Internet", addrs = listOf("192.168.1.20"))
        val tun = NetRoutes.Iface(9, "singbox_tun", metric = 5, up = true, addrs = listOf("172.18.0.1"))
        val routes = listOf(
            NetRoutes.Route(5, "0.0.0.0/0", "192.168.1.1", 0),
            NetRoutes.Route(9, "0.0.0.0/1", "", 0), NetRoutes.Route(9, "128.0.0.0/1", "", 0),
        )
        val s = NetRoutes.Snapshot(mapOf(5 to wifi, 9 to tun), routes)
        assertEquals("singbox_tun", NetRoutes.foreignTunnel(s)?.alias)
        assertEquals("Wi-Fi", NetRoutes.physical(s)?.alias)
        val plain = NetRoutes.Snapshot(mapOf(5 to wifi), routes.take(1))
        assertNull(NetRoutes.foreignTunnel(plain))
    }
}
