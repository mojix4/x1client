package app.xo.dns

import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/** Small DNS helpers: build an A query, read the answer, send over UDP or TCP. */
object DnsWire {
    const val CHECK_HOST = "check.xray-one"

    fun queryA(name: String, id: Int = (1..65000).random()): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf((id shr 8).toByte(), id.toByte(), 1, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        for (l in name.trimEnd('.').split('.')) {
            val b = l.toByteArray()
            out.write(b.size); out.write(b)
        }
        out.write(byteArrayOf(0, 0, 1, 0, 1))
        return out.toByteArray()
    }

    class Answer(val rcode: Int, val ips: List<String>, val truncated: Boolean)

    fun parse(m: ByteArray, len: Int = m.size): Answer? {
        if (len < 12) return null
        fun u16(i: Int) = ((m[i].toInt() and 0xff) shl 8) or (m[i + 1].toInt() and 0xff)
        val rcode = m[3].toInt() and 0x0f
        val tc = (m[2].toInt() and 0x02) != 0
        val qd = u16(4); val an = u16(6)
        var p = 12
        fun skipName() {
            while (p < len) {
                val b = m[p].toInt() and 0xff
                if (b == 0) { p++; return }
                if (b and 0xc0 == 0xc0) { p += 2; return }
                p += b + 1
            }
        }
        repeat(qd) { skipName(); p += 4 }
        val ips = mutableListOf<String>()
        repeat(an) {
            if (p >= len) return@repeat
            skipName()
            if (p + 10 > len) return Answer(rcode, ips, tc)
            val type = u16(p); val rdl = u16(p + 8); p += 10
            if (type == 1 && rdl == 4 && p + 4 <= len) ips.add("${m[p].toInt() and 0xff}.${m[p + 1].toInt() and 0xff}.${m[p + 2].toInt() and 0xff}.${m[p + 3].toInt() and 0xff}")
            p += rdl
        }
        return Answer(rcode, ips, tc)
    }

    /** One exchange over UDP. [prep] can protect the socket from the VPN. */
    fun udp(server: String, q: ByteArray, timeoutMs: Int, prep: (DatagramSocket) -> Unit = {}): ByteArray? {
        DatagramSocket().use { s ->
            prep(s)
            s.soTimeout = timeoutMs
            s.send(DatagramPacket(q, q.size, InetAddress.getByName(server), 53))
            val buf = ByteArray(4096)
            val p = DatagramPacket(buf, buf.size)
            s.receive(p)
            return buf.copyOf(p.length)
        }
    }

    fun tcp(server: String, q: ByteArray, timeoutMs: Int, prep: (Socket) -> Unit = {}): ByteArray? {
        Socket().use { s ->
            prep(s)
            s.soTimeout = timeoutMs
            s.connect(InetSocketAddress(server, 53), timeoutMs)
            val o = DataOutputStream(s.getOutputStream())
            o.writeShort(q.size); o.write(q); o.flush()
            val i = DataInputStream(s.getInputStream())
            val n = i.readUnsignedShort()
            val r = ByteArray(n)
            i.readFully(r)
            return r
        }
    }
}
