package app.xo.data

import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull

class UsageTest {
    @Test fun parsesHeader() {
        val m = Usage.parse("upload=100; download=2000; total=10737418240; expire=1767225600")!!
        assertEquals(100L, m["upload"]); assertEquals(2000L, m["download"]); assertEquals(1767225600L, m["expire"])
        assertNull(Usage.parse("")); assertNull(Usage.parse("foo=bar"))
    }

    @Test fun weekIsDailyDifference() {
        var u = Usage()
        u = u.read(10, 100, 0, 0, 1, 100)
        u = u.read(15, 160, 0, 0, 2, 101)
        u = u.read(20, 200, 0, 0, 3, 101) // same day again: replaces
        u = u.read(5, 50, 0, 0, 4, 103)   // went down: quota reset
        val w = u.week(103)
        assertEquals(7, w.size)
        assertEquals(0L to 0L, w[3]) // day 100: one reading only, so nothing used yet that day
        assertEquals(10L to 100L, w[4])
        assertNull(w[5]) // day 102: no reading
        assertEquals(5L to 50L, w[6])
    }

    @Test fun firstDayHasAColumnAtOnce() {
        var u = Usage().read(1000, 9000, 0, 0, 1, 200)
        assertEquals(0L to 0L, u.week(200)[6])
        u = u.read(1300, 9500, 0, 0, 2, 200)
        assertEquals(300L to 500L, u.week(200)[6])
        // the day's first reading survives a save
        val back = Usage.fromJson(u.toJson())
        assertEquals(300L to 500L, back.week(200)[6])
    }

    @Test fun keepsFifteenDaysAndRoundTrips() {
        var u = Usage()
        for (d in 0L..30L) u = u.read(d, d, 0, 0, d + 1, d)
        assertEquals(15, u.days.size)
        assertEquals(u, Usage.fromJson(org.json.JSONObject(u.toJson().toString())))
    }

    @Test fun daysLeft() {
        val u = Usage(expire = 86_400L * 10, at = 1)
        assertEquals(10, u.daysLeft(0)); assertEquals(1, u.daysLeft(86_400_000L * 9 + 1)); assertNull(Usage(at = 1).daysLeft())
    }

    @Test fun pingCacheDropsTestingAndUnknownIds() {
        val s = PingCache.encode(mapOf("a" to 120, "b" to -2, "c" to -1, "gone" to 50), mapOf("a" to 1), setOf("a", "b", "c"))
        val d = PingCache.decode(s)
        assertEquals(mapOf("a" to (120 to 1), "c" to (-1 to 0)), d)
    }
}
