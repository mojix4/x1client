package app.xo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class NamesTest {
    @Test fun picksLowestFreeTwoDigitNumber() {
        assertEquals("01", Names.pick(emptyList()))
        assertEquals("02", Names.pick(listOf("01", "my sub")))
        assertEquals("03", Names.pick(listOf("01", "02", "04")))
        assertEquals("10", Names.pick((1..9).map { "0$it" }))
        assertEquals("100", Names.pick((1..99).map { it.toString().padStart(2, '0') }))
    }

    @Test fun recognisesOnlyOldMadeUpNames() {
        assertTrue(Names.isLegacy("باد شمال"))
        assertTrue(Names.isLegacy("سیمرغ 7"))
        assertFalse(Names.isLegacy("باد شمالی"))
        assertFalse(Names.isLegacy("سرور من"))
        assertFalse(Names.isLegacy("01"))
    }

    @Test fun migrationRenamesOnlyAutoNames() {
        val s = State(
            ribbons = listOf(
                Ribbon("a", "باد شمال"), Ribbon("b", "سرور من"), Ribbon("c", "ققنوس 12"), Ribbon("d", "01"),
            ),
            tunnels = listOf(
                WgTun("t1", "باد شمال · WireGuard", "x", ribbon = "a"),
                WgTun("t2", "تندر", "y"),
                WgTun("t3", "گیم", "z"),
            ),
        )
        val m = Names.migrate(s)
        assertEquals(listOf("02", "سرور من", "03", "01"), m.ribbons.map { it.name })
        assertEquals("02 · WireGuard", m.tunnels[0].name)
        assertEquals("04", m.tunnels[1].name)
        assertEquals("گیم", m.tunnels[2].name)
        // ids, links and everything else stay
        assertEquals(s.ribbons.map { it.id }, m.ribbons.map { it.id })
    }

    @Test fun migrationLeavesCleanStateAlone() {
        val s = State(ribbons = listOf(Ribbon("a", "01"), Ribbon("b", "Work")))
        assertSame(s, Names.migrate(s))
    }
}
