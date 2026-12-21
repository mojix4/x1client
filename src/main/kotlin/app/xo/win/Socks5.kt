package app.xo.win

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Socket

/** Just enough SOCKS5 (no auth, CONNECT by domain) and HTTP/1.1 to time a request through Xray. */
object Socks5 {
    fun connect(s: Socket, host: String, port: Int) {
        val o = s.getOutputStream()
        val i = s.getInputStream()
        o.write(byteArrayOf(5, 1, 0)); o.flush()
        if (readN(i, 2)[1].toInt() != 0) throw IOException("socks auth refused")
        val h = host.toByteArray()
        val req = ByteArrayOutputStream()
        req.write(byteArrayOf(5, 1, 0, 3, h.size.toByte())); req.write(h)
        req.write(port shr 8 and 0xff); req.write(port and 0xff)
        o.write(req.toByteArray()); o.flush()
        val head = readN(i, 4)
        if (head[1].toInt() != 0) throw IOException("socks connect failed: ${head[1]}")
        val skip = when (head[3].toInt()) {
            1 -> 4
            4 -> 16
            3 -> i.read().also { if (it < 0) throw IOException("eof") }
            else -> throw IOException("socks: bad address type")
        }
        readN(i, skip + 2)
    }

    /** Reads one HTTP/1.1 response (status line, headers, a Content-Length body) and returns its status code. */
    fun readResponse(i: InputStream): Int {
        val status = line(i)
        val code = status.split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("bad status: $status")
        var len = 0
        while (true) {
            val l = line(i)
            if (l.isEmpty()) break
            if (l.startsWith("content-length:", true)) len = l.substringAfter(':').trim().toIntOrNull() ?: 0
        }
        if (len > 0) readN(i, len)
        return code
    }

    private fun line(i: InputStream): String {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = i.read()
            if (c < 0) throw IOException("eof")
            if (c == '\n'.code) break
            if (c != '\r'.code) b.write(c)
            if (b.size() > 8192) throw IOException("line too long")
        }
        return b.toString(Charsets.ISO_8859_1)
    }

    private fun readN(i: InputStream, n: Int): ByteArray {
        val out = ByteArray(n)
        var off = 0
        while (off < n) {
            val r = i.read(out, off, n - off)
            if (r < 0) throw IOException("eof")
            off += r
        }
        return out
    }
}
