package app.xo.ui

import app.xo.Crash
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashTextTest {
    @Test fun picksTheStderrWrittenLastBeforeTheCrash() {
        val crashAt = 1_000_000L
        // the restarted process wrote a new file after the crash; the old one is "prev"
        val files = listOf("new run" to crashAt + 60_000, "panic: boom" to crashAt - 2_000)
        assertEquals("panic: boom", Crash.pickStderr(files, crashAt))
        // a few seconds of clock slack still counts
        assertEquals("late", Crash.pickStderr(listOf("late" to crashAt + 5_000), crashAt))
        assertNull(Crash.pickStderr(listOf("after" to crashAt + 60_000), crashAt))
        assertNull(Crash.pickStderr(listOf("  " to crashAt - 1), crashAt))
        assertNull(Crash.pickStderr(emptyList(), crashAt))
    }

    @Test fun tailKeepsTheEndFromALineStart() {
        assertEquals("short", Crash.tail("short", 100))
        val long = (1..500).joinToString("\n") { "line $it" }
        val t = Crash.tail(long, 200)
        assertTrue(t.startsWith("…\n"))
        assertTrue(t.endsWith("line 500"))
        assertTrue(t.length <= 202)
        assertTrue(t.removePrefix("…\n").startsWith("line "))
    }
}
