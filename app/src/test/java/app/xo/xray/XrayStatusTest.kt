package app.xo.xray

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class XrayStatusTest {
    @Test fun statusSurvivesTheTripBetweenProcesses() {
        val s = XrayStatus(on = true, cfgId = "c1", cfgName = "01 · ایران", server = "a.example.com", socksPort = 10808, iranDirect = false, note = "یادداشت")
        assertEquals(s, XrayStatus.fromJson(s.toJson()))
        val st = XrayStatus(starting = true, cfgId = "x")
        assertEquals(st, XrayStatus.fromJson(st.toJson()))
        assertTrue(st.active)
    }

    @Test fun unreadableStatusIsOff() {
        assertEquals(XrayStatus(), XrayStatus.fromJson(null))
        assertEquals(XrayStatus(), XrayStatus.fromJson("not json"))
        assertFalse(XrayStatus.fromJson("{}").active)
    }

    @Test fun processDeathTurnsAnActiveSessionOffWithANote() {
        val on = XrayStatus(on = true, cfgId = "c", iranDirect = false)
        val d = XrayStatus.afterProcessDeath(on)
        assertFalse(d.active)
        assertEquals(XrayStatus.PROCESS_DIED, d.note)
        assertFalse(d.iranDirect)
        assertFalse(XrayStatus.afterProcessDeath(XrayStatus(starting = true)).active)
        // nothing was up: nothing to say
        val off = XrayStatus(note = "وصل نشد: x")
        assertSame(off, XrayStatus.afterProcessDeath(off))
    }

    @Test fun learnedListRoundTripsAsJson() {
        val list = listOf(LearnedSite("digikala.com", 1, 2), LearnedSite("snapp.taxi", 3, 4))
        assertEquals(list, LearnedIr.fromJson(LearnedIr.toJson(list)))
        assertEquals(emptyList<LearnedSite>(), LearnedIr.fromJson("[]"))
        assertNull(LearnedIr.fromJson("{\"h\":1}"))
        assertNull(LearnedIr.fromJson(null))
        // entries without a host are dropped, a missing "u" falls back to "t"
        assertEquals(listOf(LearnedSite("a.com", 5, 5)), LearnedIr.fromJson("""[{"h":"a.com","t":5},{"t":9}]"""))
    }
}
