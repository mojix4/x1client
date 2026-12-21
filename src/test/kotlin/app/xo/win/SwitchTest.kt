package app.xo.win

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

class SwitchTest {
    private val a = VpnRequest("a", "A", "1.2.3.4", "{}", iranDirect = true)
    private val b = a.copy(cfgId = "b", name = "B", server = "5.6.7.8")

    @Test fun anotherConfigSwitchesInPlace() {
        assertEquals(XrayWin.Mode.IN_PLACE, XrayWin.mode(running = true, apiPort = 10085, cur = a, next = b))
    }

    @Test fun nothingRunningIsFresh() {
        assertEquals(XrayWin.Mode.FRESH, XrayWin.mode(running = false, apiPort = 10085, cur = a, next = b))
        assertEquals(XrayWin.Mode.FRESH, XrayWin.mode(running = true, apiPort = 10085, cur = null, next = b))
    }

    @Test fun routingChangesRestartBehindTheKillSwitch() {
        assertEquals(XrayWin.Mode.RESTART, XrayWin.mode(true, 10085, a, b.copy(iranDirect = false)))
        assertEquals(XrayWin.Mode.RESTART, XrayWin.mode(true, 10085, a, b.copy(blockQuic = false)))
        assertEquals(XrayWin.Mode.RESTART, XrayWin.mode(true, 10085, a, b.copy(killSwitch = false)))
        // a Xray without the API (should not happen) restarts rather than disconnecting
        assertEquals(XrayWin.Mode.RESTART, XrayWin.mode(true, 0, a, b))
    }

    @Test fun killSwitchCommand() {
        // 0.1.2: no server addresses: xray.exe may reach anything, through any adapter
        val c = KillSwitch.command("C:\\Program Files\\X1\\app\\resources\\xray.exe", lan = true)
        assertEquals("SET|exe=C:\\Program Files\\X1\\app\\resources\\xray.exe|tun4=172.19.0.0/30|tun6=fdfe:dcba:9876::/126|lan=1", c)
        assertTrue(KillSwitch.command("x.exe", lan = false).endsWith("|lan=0"))
        assertFalse(runCatching { KillSwitch.command("a|b.exe", true) }.isSuccess)
    }

    @Test fun guardSourcesAreBundled() {
        val cs = javaClass.classLoader.getResourceAsStream("x1/guard.cs")!!.readBytes().decodeToString()
        val ps = javaClass.classLoader.getResourceAsStream("x1/guard.ps1")!!.readBytes().decodeToString()
        assertTrue(cs.contains("FwpmEngineOpen0") && cs.contains("FwpmFilterDeleteByKey0") && cs.contains("\"STATE\""))
        // 0.1.2: static filters (they outlive a crash), never persistent ones (a reboot always removes them)
        assertFalse(cs.contains("SESSION_FLAG_DYNAMIC"))
        assertFalse(cs.contains("FLAG_PERSISTENT"))
        // no per-server-address rule left
        assertFalse(cs.contains("strict"))
        assertTrue(ps.contains("READY"))
    }

    @Test fun inPlaceOnlyWhenTheRunningDnsKnowsTheNewServer() {
        val named = a.copy(outbound = """{"settings":{"vnext":[{"address":"a.example.com"}]}}""", serverNames = listOf("a.example.com", "b.example.com"))
        val toB = named.copy(cfgId = "b", outbound = """{"settings":{"vnext":[{"address":"B.example.com"}]}}""")
        val toC = named.copy(cfgId = "c", outbound = """{"settings":{"servers":[{"address":"c.example.com"}]}}""")
        val toIp = named.copy(cfgId = "d", outbound = """{"settings":{"servers":[{"address":"5.6.7.8"}]}}""")
        assertEquals(XrayWin.Mode.IN_PLACE, XrayWin.mode(true, 10085, named, toB))
        assertEquals(XrayWin.Mode.IN_PLACE, XrayWin.mode(true, 10085, named, toIp))
        // a server the running Xray cannot resolve direct (a config added later): restart behind the kill switch
        assertEquals(XrayWin.Mode.RESTART, XrayWin.mode(true, 10085, named, toC))
        // the override lists and learning are in the config: a change restarts
        assertEquals(XrayWin.Mode.RESTART, XrayWin.mode(true, 10085, named, toB.copy(alwaysVpn = "x.com")))
        assertEquals(XrayWin.Mode.RESTART, XrayWin.mode(true, 10085, named, toB.copy(alwaysDirect = "y.com")))
        assertEquals(XrayWin.Mode.RESTART, XrayWin.mode(true, 10085, named, toB.copy(learnIr = true)))
    }

    @Test fun timelineKeepsTheLatest() {
        Timeline.clear()
        repeat(250) { Timeline.add("e$it") }
        val lines = Timeline.text().lines()
        assertEquals(200, lines.size)
        assertTrue(lines.last().endsWith("e249"))
    }
}
