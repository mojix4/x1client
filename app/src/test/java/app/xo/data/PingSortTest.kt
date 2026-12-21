package app.xo.data

import org.junit.Assert.assertEquals
import org.junit.Test

class PingSortTest {
    private fun cfg(id: String) = Cfg(id, id, "vless", "h$id", 443, "k", "vless://x@h$id:443")
    private fun ids(l: List<Cfg>) = l.joinToString("") { it.id }

    @Test fun measuredFirstNeverMeasuredMiddleFailedLast() {
        val all = listOf(cfg("a"), cfg("b"), cfg("c"), cfg("d"), cfg("e"))
        val ms = mapOf("a" to -1, "b" to 300, "d" to 90, "e" to -1) // c never measured
        assertEquals("dbcae", ids(PingSort.order(all) { ms[it.id] }))
    }

    @Test fun equalPingsAndNothingMeasuredKeepSubscriptionOrder() {
        val all = listOf(cfg("a"), cfg("b"), cfg("c"))
        assertEquals("abc", ids(PingSort.order(all) { null }))
        assertEquals("abc", ids(PingSort.order(all) { 100 }))
    }

    @Test fun keepHoldsTheShownOrderDropsGoneAndAppendsNew() {
        val all = listOf(cfg("a"), cfg("b"), cfg("c"), cfg("new"))
        assertEquals("cabnew", ids(PingSort.keep(all, listOf("c", "gone", "a", "b"))))
        assertEquals("abcnew", ids(PingSort.keep(all, null)))
    }
}
