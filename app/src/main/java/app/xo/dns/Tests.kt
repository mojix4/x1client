package app.xo.dns

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

data class TestItem(val title: String, val ok: Boolean?, val detail: String)

/** Checks the whole path, from reaching the entry to the phone's own DNS. */
object Tests {
    /** Quick check before connecting: the entry activates this network and its DNS answers. */
    /** null when [ip] activates and answers DNS; otherwise why not. */
    suspend fun entryWorks(ip: String, key: String, tcp: Boolean): String? = withContext(Dispatchers.IO) {
        DnsVpnService.activate(ip, key)?.let { return@withContext it }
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

    suspend fun run(ctx: Context, ip: String, key: String): List<TestItem> = withContext(Dispatchers.IO) {
        val out = mutableListOf<TestItem>()
        val on = DnsVpnService.status.value.on && DnsVpnService.status.value.entry == ip

        // 1. the entry answers at all
        val reach = try {
            Socket().use { it.connect(InetSocketAddress(ip, 80), 5000) }; true
        } catch (_: Exception) { false }
        out += TestItem("رسیدن به ورودی", reach, if (reach) "$ip پورت ۸۰ باز است" else "$ip روی پورت ۸۰ جواب نمی‌دهد")

        // 2. activation
        val act = if (reach) DnsVpnService.activate(ip, key) else "ورودی در دسترس نیست"
        out += TestItem("فعال‌سازی", act == null, act ?: "این شبکه فعال شد")

        // 3. the entry's DNS, asked directly (UDP, then TCP)
        val q = DnsWire.queryA(DnsWire.CHECK_HOST)
        var udpOk = false
        val udp = try { DnsWire.parse(DnsWire.udp(ip, q, 3000)!!) } catch (_: Exception) { null }
        if (udp != null) {
            udpOk = udp.rcode == 0 && ip in udp.ips
            out += TestItem("DNS ورودی (UDP)", udpOk, when {
                udpOk -> "جواب درست: $ip"
                udp.rcode == 5 -> "ورودی جواب را رد کرد: این آدرس فعال نیست"
                else -> "جواب نامعمول (کد ${udp.rcode})"
            })
        } else {
            val tcp = try { DnsWire.parse(DnsWire.tcp(ip, q, 5000)!!) } catch (_: Exception) { null }
            val ok = tcp != null && tcp.rcode == 0 && ip in tcp.ips
            out += TestItem("DNS ورودی", ok, if (ok) "UDP 53 بسته است ولی TCP کار می‌کند؛ X1 خودش به TCP می‌رود" else "پورت ۵۳ ورودی جواب نمی‌دهد")
        }

        // 4. Private DNS
        val pd = PrivateDns.mode(ctx)
        out += when {
            pd != "hostname" -> TestItem("Private DNS گوشی", true, "مزاحم نیست ($pd)")
            on && PrivateDns.canWrite(ctx) -> TestItem("Private DNS گوشی", true, "X1 موقتاً خاموشش کرده")
            else -> TestItem("Private DNS گوشی", false, "روی «${PrivateDns.host(ctx)}» است و DNS را دور می‌زند")
        }

        // 5 & 6. the phone's own DNS and a web request, only while DNS is on
        if (on) {
            val sys = try { InetAddress.getAllByName(DnsWire.CHECK_HOST).map { it.hostAddress } } catch (_: Exception) { emptyList() }
            val sysOk = ip in sys
            out += TestItem("DNS گوشی", sysOk, if (sysOk) "گوشی از ورودی جواب می‌گیرد" else "گوشی هنوز از DNS دیگری می‌پرسد")
            val web = try {
                val c = URL("http://${DnsWire.CHECK_HOST}/").openConnection() as HttpURLConnection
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
            out += TestItem("DNS گوشی", null, "برای این تست اول DNS را روشن کنید")
        }
        out
    }
}
