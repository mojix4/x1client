package app.xo.xray

import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream

/**
 * IPv4 ranges of one country from Xray's geoip.dat (the same file the core
 * routes with, so "Iranian" here means exactly what geoip:ir means to Xray).
 * The file is a protobuf GeoIPList { repeated GeoIP entry = 1 }, GeoIP
 * { string country_code = 1; repeated CIDR cidr = 2; ... }, CIDR { bytes ip = 1;
 * uint32 prefix = 2 }. Read as a stream: only the wanted country is kept in memory.
 */
class IpSet(private val starts: LongArray, private val ends: LongArray) {
    val size get() = starts.size

    fun contains(ip: String): Boolean {
        val v = v4(ip) ?: return false
        var lo = 0; var hi = starts.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            when {
                v < starts[mid] -> hi = mid - 1
                v > ends[mid] -> lo = mid + 1
                else -> return true
            }
        }
        return false
    }

    companion object {
        fun v4(ip: String): Long? {
            val p = ip.trim().split('.')
            if (p.size != 4) return null
            var v = 0L
            for (o in p) {
                if (o.isEmpty() || o.length > 3 || !o.all { it.isDigit() }) return null
                val n = o.toInt(); if (n > 255) return null
                v = (v shl 8) or n.toLong()
            }
            return v
        }

        /** From (address, prefix) pairs; overlapping ranges are merged. */
        fun of(cidrs: List<Pair<Long, Int>>): IpSet {
            val r = cidrs.map { (a, len) ->
                val mask = if (len == 0) 0L else (0xFFFFFFFFL shl (32 - len)) and 0xFFFFFFFFL
                val s = a and mask
                s to (s or (mask.inv() and 0xFFFFFFFFL))
            }.sortedBy { it.first }
            val st = ArrayList<Long>(); val en = ArrayList<Long>()
            for ((s, e) in r) {
                if (en.isNotEmpty() && s <= en.last() + 1) { if (e > en.last()) en[en.size - 1] = e }
                else { st += s; en += e }
            }
            return IpSet(st.toLongArray(), en.toLongArray())
        }

        fun parse(cidrs: List<String>): IpSet = of(cidrs.mapNotNull { c ->
            val a = v4(c.substringBefore('/')) ?: return@mapNotNull null
            val len = if (c.contains('/')) c.substringAfter('/').toIntOrNull() ?: return@mapNotNull null else 32
            if (len !in 0..32) null else a to len
        })
    }
}

object GeoIp {
    private var cache: Triple<String, Long, IpSet>? = null

    /** geoip:<cc> (IPv4 part) from [file], cached while the file is unchanged. Null when unreadable. */
    @Synchronized
    fun load(file: File, cc: String = "IR"): IpSet? {
        val key = file.absolutePath + "|" + cc.uppercase() + "|" + file.length()
        cache?.let { if (it.first == key && it.second == file.lastModified()) return it.third }
        val set = try { file.inputStream().use { read(it, cc) } } catch (_: Exception) { null } ?: return null
        cache = Triple(key, file.lastModified(), set)
        return set
    }

    fun read(input: InputStream, cc: String): IpSet? {
        val inp = BufferedInputStream(input, 1 shl 16)
        val want = cc.uppercase()
        while (true) {
            val tag = varint(inp) ?: return null
            if (tag.toInt() and 7 != 2) return null // only length-delimited entries are expected
            val len = varint(inp) ?: return null
            if (tag.toInt() ushr 3 != 1) { skip(inp, len); continue }
            // country_code is field 1 and comes first
            var used = 0L
            val t2 = varint(inp) ?: return null; used += vlen(t2)
            if (t2.toInt() != 0x0A) { skip(inp, len - used); continue }
            val l2 = varint(inp) ?: return null; used += vlen(l2)
            if (l2 > 16) { skip(inp, len - used); continue }
            val code = String(readN(inp, l2.toInt()) ?: return null); used += l2
            if (!code.equals(want, ignoreCase = true)) { skip(inp, len - used); continue }
            val body = readN(inp, (len - used).toInt()) ?: return null
            return IpSet.of(cidrs(body))
        }
    }

    private fun cidrs(b: ByteArray): List<Pair<Long, Int>> {
        val out = ArrayList<Pair<Long, Int>>()
        var i = 0
        fun vi(): Long { var r = 0L; var s = 0; while (true) { val x = b[i++].toInt() and 0xff; r = r or ((x and 0x7f).toLong() shl s); if (x < 0x80) return r; s += 7 } }
        while (i < b.size) {
            val tag = vi().toInt()
            when (tag and 7) {
                0 -> vi()
                2 -> {
                    val len = vi().toInt(); val end = i + len
                    if (tag ushr 3 == 2) {
                        var ip: ByteArray? = null; var prefix = -1
                        while (i < end) {
                            val t = vi().toInt()
                            when {
                                t == 0x0A -> { val l = vi().toInt(); ip = b.copyOfRange(i, i + l); i += l }
                                t == 0x10 -> prefix = vi().toInt()
                                t and 7 == 0 -> vi()
                                t and 7 == 2 -> { val l = vi().toInt(); i += l }
                                else -> { i = end }
                            }
                        }
                        if (ip != null && ip.size == 4 && prefix in 0..32) {
                            val a = ip.fold(0L) { acc, x -> (acc shl 8) or (x.toLong() and 0xff) }
                            out += a to prefix
                        }
                    }
                    i = end
                }
                5 -> i += 4
                1 -> i += 8
                else -> return out
            }
        }
        return out
    }

    private fun vlen(v: Long): Int { var n = 1; var x = v ushr 7; while (x != 0L) { n++; x = x ushr 7 }; return n }

    private fun varint(inp: InputStream): Long? {
        var r = 0L; var s = 0
        while (true) {
            val x = inp.read(); if (x < 0) return null
            r = r or ((x and 0x7f).toLong() shl s)
            if (x < 0x80) return r
            s += 7; if (s > 63) return null
        }
    }

    private fun readN(inp: InputStream, n: Int): ByteArray? {
        val b = ByteArray(n); var off = 0
        while (off < n) { val k = inp.read(b, off, n - off); if (k < 0) return null; off += k }
        return b
    }

    private fun skip(inp: InputStream, n: Long) {
        var left = n
        while (left > 0) {
            val k = inp.skip(left)
            if (k <= 0) { if (inp.read() < 0) return; left-- } else left -= k
        }
    }
}
