package app.xo.dns

import app.xo.win.DnsMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

data class TestItem(val title: String, val ok: Boolean?, val detail: String)

/**
 * Checks the whole path, from reaching the entry to Windows' own DNS.
 * Windows copy of app/.../dns/Tests.kt: the Private DNS check of Android is
 * replaced by a look at the adapters X1 changed.
 */
object Tests {
    /** null when [ip] activates and answers DNS; otherwise why not. */
    suspend fun entryWorks(ip: String, key: String, tcp: Boolean): String? = withContext(Dispatchers.IO) {
        DnsMode.activate(ip, key)?.let { return@withContext it }
        val q = DnsWire.queryA(DnsWire.CHECK_HOST)
        fun ok(r: ByteArray?) = r != null && DnsWire.parse(r)?.let { it.rcode == 0 && ip in it.ips } == true
        val good = (!tcp && try { ok(DnsWire.udp(ip, q, 2500)) } catch (_: Exception) { false }) ||
            try { ok(DnsWire.tcp(ip, q, 4000)) } catch (_: Exception) { false }
        if (good) null else "فعال شد ولی DNS ورودی جواب درست نداد"
    }

    /** Round trip of one DNS question to the entry: the live ping while DNS is on. */
    fun dnsRtt(ip: String, tcp: Boolean): Int = try {
        val q = DnsWire.queryA(DnsWire.CHECK_HOST)
        val t0 = System.nanoTime()
        val r = (if (tcp) null else try { DnsWire.udp(ip, q, 2000) } catch (_: Exception) { null }) ?: DnsWire.tcp(ip, q, 3000)
        if (r == null) -1 else ((System.nanoTime() - t0) / 1_000_000).toInt().coerceAtLeast(1)
    } catch (_: Exception) {
        -1
    }

    suspend fun run(ip: String, key: String): List<TestItem> = withContext(Dispatchers.IO) {
        val out = mutableListOf<TestItem>()
        val st = DnsMode.status.value
        val on = st.on && st.entry == ip

        // 1. the entry answers at all
        val reach = try {
            Socket().use { it.connect(InetSocketAddress(ip, 80), 5000) }; true
        } catch (_: Exception) { false }
        out += TestItem("رسیدن به ورودی", reach, if (reach) "$ip پورت ۸۰ باز است" else "$ip روی پورت ۸۰ جواب نمی‌دهد")

        // 2. activation
        val act = if (reach) DnsMode.activate(ip, key) else "ورودی در دسترس نیست"
        out += TestItem("فعال‌سازی", act == null, act ?: "این شبکه فعال شد")

        // 3. the entry's DNS, asked directly (UDP, then TCP)
        val q = DnsWire.queryA(DnsWire.CHECK_HOST)
        val udp = try { DnsWire.parse(DnsWire.udp(ip, q, 3000)!!) } catch (_: Exception) { null }
        if (udp != null) {
            val udpOk = udp.rcode == 0 && ip in udp.ips
            out += TestItem("DNS ورودی (UDP)", udpOk, when {
                udpOk -> "جواب درست: $ip"
                udp.rcode == 5 -> "ورودی جواب را رد کرد: این آدرس فعال نیست"
                else -> "جواب نامعمول (کد ${udp.rcode})"
            })
        } else {
            val tcp = try { DnsWire.parse(DnsWire.tcp(ip, q, 5000)!!) } catch (_: Exception) { null }
            val ok = tcp != null && tcp.rcode == 0 && ip in tcp.ips
            out += TestItem("DNS ورودی", ok, if (ok) "UDP 53 بسته است ولی TCP کار می‌کند؛ حالت TCP را روشن کنید (X1 خودش هم می‌رود)" else "پورت ۵۳ ورودی جواب نمی‌دهد")
        }

        // 4 & 5. Windows' own DNS and a web request, only while DNS is on
        if (on) {
            out += TestItem(
                "کارت‌های شبکه", st.adapters.isNotEmpty(),
                if (st.adapters.isNotEmpty()) "DNS این‌ها روی ${if (st.local) "X1 (127.0.0.1)" else ip} است: " + st.adapters.joinToString("، ") else "DNS هیچ کارتی عوض نشده"
            )
            val sys = try { InetAddress.getAllByName(DnsWire.CHECK_HOST).map { it.hostAddress } } catch (_: Exception) { emptyList() }
            val sysOk = ip in sys
            out += TestItem("DNS ویندوز", sysOk, if (sysOk) "ویندوز از ورودی جواب می‌گیرد" else "ویندوز هنوز از DNS دیگری می‌پرسد")
            val web = try {
                val c = URL("http://${DnsWire.CHECK_HOST}/").openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
                c.connectTimeout = 6000; c.readTimeout = 6000
                val t = c.inputStream.bufferedReader().readLine() ?: ""
                c.disconnect(); t
            } catch (e: Exception) { "" }
            out += TestItem("مسیر وب", web.startsWith("XO-OK"), when {
                web.startsWith("XO-OK") -> "صفحه‌ی تست از ورودی باز شد"
                web.startsWith("XO-NOACT") -> "به ورودی رسید ولی این آدرس فعال نیست"
                else -> "صفحه‌ی تست باز نشد"
            })
        } else {
            out += TestItem("DNS ویندوز", null, "برای این تست اول DNS را روشن کنید")
        }
        out
    }
}
