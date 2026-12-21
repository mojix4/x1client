package app.xo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoSwitchTest {
    private fun ids(l: List<AutoSwitch.Cand>) = l.joinToString("") { it.id }
    private val all = listOf(
        AutoSwitch.Cand("cur", 400, "1.1.1.1"),
        AutoSwitch.Cand("a", 300, "1.1.1.1"),
        AutoSwitch.Cand("warp", 100, "9.9.9.9"),   // other exit IP
        AutoSwitch.Cand("new", 200, null),         // exit IP not known yet
        AutoSwitch.Cand("dead", -1, "1.1.1.1"),
    )

    @Test fun sameIpKeepsSameAndUnknownBestFirst() {
        assertEquals("newa", ids(AutoSwitch.candidates(all, "cur", "1.1.1.1", anyIp = false)))
    }

    @Test fun anyIpTakesEveryAnsweringConfig() {
        assertEquals("warpnewa", ids(AutoSwitch.candidates(all, "cur", "1.1.1.1", anyIp = true)))
    }

    @Test fun unknownCurrentIpTriesNothingUnlessAnyIp() {
        assertEquals("", ids(AutoSwitch.candidates(all, "cur", null, anyIp = false)))
        assertEquals("warpnewa", ids(AutoSwitch.candidates(all, "cur", null, anyIp = true)))
    }

    @Test fun betterNeedsAClearGainOrADeadCurrent() {
        assertTrue(AutoSwitch.better(-1, 500))
        assertTrue(AutoSwitch.better(null, 500))
        assertTrue(AutoSwitch.better(400, 300))
        assertFalse(AutoSwitch.better(400, 380))   // < 30 ms
        assertFalse(AutoSwitch.better(120, 100))   // < 20 %
        assertFalse(AutoSwitch.better(400, -1))
    }
}
