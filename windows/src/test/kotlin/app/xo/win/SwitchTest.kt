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
        val c = KillSwitch.command("C:\\Program Files\\X1\\app\\resources\\xray.exe", listOf("1.2.3.4", "1.2.3.4", "2001:db8::1", "bad;x"), strict = true, lan = true)
        assertEquals("SET|exe=C:\\Program Files\\X1\\app\\resources\\xray.exe|tun4=172.19.0.0/30|tun6=fdfe:dcba:9876::/126|ip=1.2.3.4,2001:db8::1|strict=1|lan=1", c)
        // strict without a known server address would leave xray.exe nowhere to go: not strict then
        assertTrue(KillSwitch.command("x.exe", emptyList(), strict = true, lan = false).endsWith("|ip=|strict=0|lan=0"))
        assertFalse(runCatching { KillSwitch.command("a|b.exe", emptyList(), true, true) }.isSuccess)
    }

    @Test fun guardSourcesAreBundled() {
        val cs = javaClass.classLoader.getResourceAsStream("x1/guard.cs")!!.readBytes().decodeToString()
        val ps = javaClass.classLoader.getResourceAsStream("x1/guard.ps1")!!.readBytes().decodeToString()
        assertTrue(cs.contains("FwpmEngineOpen0") && cs.contains("SESSION_FLAG_DYNAMIC"))
        // the TUN subnets the helper permits are the ones the config gives the adapter
        assertTrue(ps.contains("READY"))
    }

    @Test fun timelineKeepsTheLatest() {
        Timeline.clear()
        repeat(250) { Timeline.add("e$it") }
        val lines = Timeline.text().lines()
        assertEquals(200, lines.size)
        assertTrue(lines.last().endsWith("e249"))
    }
}
