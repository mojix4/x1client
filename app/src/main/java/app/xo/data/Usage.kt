package app.xo.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * 0.5.3: what a sub's `subscription-userinfo` header says (bytes used up and
 * down, the quota, the expiry), plus one reading per day for the weekly chart.
 * The panel's counters are totals since the quota began, so a day's use is
 * the difference from the reading before it.
 */
data class Usage(
    val up: Long = 0,
    val down: Long = 0,
    val total: Long = 0,   // 0 = unlimited / not given
    val expire: Long = 0,  // unix seconds, 0 = never / not given
    val at: Long = 0,      // when it was read (ms), 0 = never
    val days: List<Day> = emptyList(),
) {
    /**
     * The counters as last read on [day] (days since 1970, local time), and
     * (0.5.6) as first read that day, so the first day already has a column.
     */
    data class Day(val day: Long, val up: Long, val down: Long, val up0: Long = up, val down0: Long = down)

    val known: Boolean get() = at > 0
    val used: Long get() = up + down

    /** Whole days left (rounded up), or null when the sub does not expire. */
    fun daysLeft(now: Long = System.currentTimeMillis()): Int? =
        if (expire <= 0) null else Math.ceil((expire * 1000.0 - now) / 86_400_000.0).toInt().coerceAtLeast(0)

    /** A new reading at [now] on local day [today]; keeps the last 15 days. */
    fun read(up: Long, down: Long, total: Long, expire: Long, now: Long, today: Long): Usage {
        val first = days.firstOrNull { it.day == today }
        val d = days.filter { it.day != today && it.day > today - 15 } + Day(today, up, down, first?.up0 ?: up, first?.down0 ?: down)
        return Usage(up, down, total, expire, now, d.sortedBy { it.day })
    }

    /**
     * The 7 days ending [today], oldest first: (upload, download) used that
     * day, or null when there is no reading for it. Counted from the last
     * reading of the day before, or (0.5.6) when there is none, from the
     * day's first reading. A counter that went down means the quota was
     * reset: that day counts from 0.
     */
    fun week(today: Long): List<Pair<Long, Long>?> = (today - 6..today).map { d ->
        val cur = days.firstOrNull { it.day == d } ?: return@map null
        val prev = days.lastOrNull { it.day < d }
        fun delta(a: Long, b: Long) = if (a >= b) a - b else a
        if (prev != null) delta(cur.up, prev.up) to delta(cur.down, prev.down)
        else delta(cur.up, cur.up0) to delta(cur.down, cur.down0)
    }

    fun toJson(): JSONObject = JSONObject().put("up", up).put("down", down).put("total", total).put("expire", expire).put("at", at)
        .put("days", JSONArray(days.map { JSONArray().put(it.day).put(it.up).put(it.down).put(it.up0).put(it.down0) }))

    companion object {
        /** `upload=1; download=2; total=3; expire=4` (any order, any spacing); null when there is nothing useful. */
        fun parse(header: String?): Map<String, Long>? {
            if (header.isNullOrBlank()) return null
            val m = header.split(';', ',').mapNotNull { p ->
                val k = p.substringBefore('=').trim().lowercase()
                val v = p.substringAfter('=', "").trim().toDoubleOrNull()?.toLong() ?: return@mapNotNull null
                k to v
            }.toMap()
            return if (m.keys.any { it in setOf("upload", "download", "total", "expire") }) m else null
        }

        fun fromJson(j: JSONObject?): Usage {
            if (j == null) return Usage()
            val a = j.optJSONArray("days") ?: JSONArray()
            val days = (0 until a.length()).mapNotNull { i ->
                val x = a.optJSONArray(i) ?: return@mapNotNull null
                Day(x.optLong(0), x.optLong(1), x.optLong(2), x.optLong(3, x.optLong(1)), x.optLong(4, x.optLong(2)))
            }
            return Usage(j.optLong("up"), j.optLong("down"), j.optLong("total"), j.optLong("expire"), j.optLong("at"), days)
        }

        /** Today as days since 1970 in this device's time zone. */
        fun today(now: Long = System.currentTimeMillis()): Long =
            Math.floorDiv(now + java.util.TimeZone.getDefault().getOffset(now), 86_400_000L)

        /** 12.3 GB style, Persian-friendly units. */
        fun size(b: Long): String = when {
            b >= 1L shl 40 -> "%.1f TB".format(b / (1L shl 40).toDouble())
            b >= 1L shl 30 -> "%.1f GB".format(b / (1L shl 30).toDouble())
            b >= 1L shl 20 -> "%.0f MB".format(b / (1L shl 20).toDouble())
            else -> "%.0f KB".format(b / 1024.0)
        }
    }
}

/** 0.5.3: the last pings, kept across restarts: config id -> (ms, tab); -2 (still testing) is not kept. */
object PingCache {
    fun encode(pings: Map<String, Int>, tabs: Map<String, Int>, keep: Set<String>): String {
        val j = JSONObject()
        pings.forEach { (id, ms) -> if (id in keep && ms >= -1) j.put(id, JSONArray().put(ms).put(tabs[id] ?: 0)) }
        return j.toString()
    }

    fun decode(s: String?): Map<String, Pair<Int, Int>> = try {
        val j = JSONObject(s ?: "{}")
        j.keys().asSequence().mapNotNull { k ->
            val a = j.optJSONArray(k) ?: return@mapNotNull null
            k to (a.optInt(0) to a.optInt(1))
        }.toMap()
    } catch (_: Exception) { emptyMap() }
}
