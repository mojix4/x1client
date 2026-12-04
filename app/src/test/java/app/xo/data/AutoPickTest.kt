package app.xo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoPickTest {
    private fun cfg(id: String) = Cfg(id, id, "vless", "h$id", 443, "k", "vless://x@h$id:443")

    @Test fun lowestPingOfThisTabWins() {
        val all = listOf(cfg("a"), cfg("b"), cfg("c"))
        val pings = mapOf("a" to 300, "b" to 120, "c" to 80)
        val tabs = mapOf("a" to 1, "b" to 1, "c" to 0) // c was measured on the DNS tab
        assertEquals("b", AutoPick.pick(all, 1, { pings[it] }, { tabs[it] })?.id)
        assertEquals("c", AutoPick.pick(all, 0, { pings[it] }, { tabs[it] })?.id)
    }

    @Test fun failedAndRunningPingsAreSkipped() {
        val all = listOf(cfg("a"), cfg("b"))
        val pings = mapOf("a" to -1, "b" to -2)
        val tabs = mapOf("a" to 1, "b" to 1)
        // nothing usable measured: the first config
        assertEquals("a", AutoPick.pick(all, 1, { pings[it] }, { tabs[it] })?.id)
    }

    @Test fun noPingsGivesFirstAndEmptyGivesNull() {
        assertEquals("a", AutoPick.pick(listOf(cfg("a"), cfg("b")), 0, { null }, { null })?.id)
        assertNull(AutoPick.pick(emptyList(), 0, { null }, { null }))
    }
}
