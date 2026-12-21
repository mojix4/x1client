package app.xo.win

import org.junit.Assert.assertEquals
import org.junit.Test

class DropWatchTest {
    private fun run(vararg ss: XrayStatus): List<Boolean> {
        var up = false
        return ss.map { s -> val (u, a) = DropWatch.next(up, s); up = u; a }
    }

    @Test fun userStopIsQuiet() {
        assertEquals(listOf(false, false, false), run(XrayStatus(starting = true), XrayStatus(on = true), XrayStatus()))
    }

    @Test fun dropWarnsOnce() {
        assertEquals(listOf(false, true, false), run(XrayStatus(on = true), XrayStatus(note = "x", blocked = true), XrayStatus(note = "x")))
    }

    @Test fun failedReconnectWarns() {
        assertEquals(listOf(false, false, true), run(XrayStatus(on = true), XrayStatus(starting = true), XrayStatus(note = "x")))
    }

    @Test fun firstConnectFailingIsNotADrop() {
        assertEquals(listOf(false, false), run(XrayStatus(starting = true), XrayStatus(note = "وصل نشد")))
    }
}
