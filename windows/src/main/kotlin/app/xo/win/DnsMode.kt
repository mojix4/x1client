package app.xo.win

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class DnsStatus(
    val on: Boolean = false,
    val starting: Boolean = false,
    val entry: String = "",
    val cfgName: String = "",
    val activated: Boolean = false,
    val until: Long = 0,
    val note: String = "",
    val tcp: Boolean = false,
    /** true while X1's own forwarder (127.0.0.1) is in the path: queries are counted */
    val local: Boolean = false,
    val queries: Long = 0,
    val failed: Long = 0,
    /** names of the adapters whose DNS points at the entry */
    val adapters: List<String> = emptyList(),
)

/**
 * The DNS tab on Windows. Same flow as the Android app's DnsVpnService:
 * activate this network at the entry (signed /xo-act2/, or the classic /xo-act/<key>),
 * then make the entry the system's DNS, re-activating on a schedule (before
 * XO-Unblock-Hours runs out) and whenever the network changes. Instead of a
 * DNS-only VPN, Windows itself is told to use the entry: the IPv4 DNS of the
 * active adapters plus an NRPT rule for "." (see [DnsGuard], which also puts
 * everything back). TCP mode puts [LocalDns] (127.0.0.1) in between.
 */
object DnsMode {
    val status = MutableStateFlow(DnsStatus())
    val guard: DnsGuard by lazy { DnsGuard(File(Paths.state, "dns-backup.json"), if (Paths.isWindows) WinDns() else NoDns) }

    private var scope: CoroutineScope? = null
    private var local: LocalDns? = null
    @Volatile private var ip = ""
    @Volatile private var key = ""
    @Volatile private var hours = 24
    @Volatile private var forceTcp = false

    /**
     * 0.2.0 (Android 0.4.9): entries known to take signed activation (XRay One
     * >= 0.28.5). Once one has, the plain key is never sent to it again, so
     * nobody on the path can force the old form.
     */
    private val actPrefs: Prefs by lazy { Prefs(File(Paths.data, "activation.properties")) }

    private class ActReply(val code: Int, val v2: Boolean, val time: Long?)

    private fun get(url: String): ActReply {
        val c = URL(url).openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
        c.connectTimeout = 6000; c.readTimeout = 8000
        c.instanceFollowRedirects = false
        try {
            val code = c.responseCode
            return ActReply(code, c.getHeaderField("XO-Act") == "2", c.getHeaderField("XO-Time")?.toLongOrNull())
        } finally {
            c.disconnect()
        }
    }

    private fun answer(code: Int): String? = when (code) {
        200 -> null
        404 -> "ورودی این کلید را نمی‌شناسد (ساب غیرفعال است یا تحریم‌شکن روی این سرور خاموش است)"
        else -> "پاسخ نامعمول ورودی: $code"
    }

    /**
     * 0.2.0 (Android 0.4.9, issue #1 finding 2): signed, one-time activation
     * first (GET http://<entry>/xo-act2/<id>/<ts>/<sig>, the key never crosses
     * the network); the classic /xo-act/<key> only for an entry that has
     * never answered the signed form. Returns null on success, else a reason.
     */
    fun activate(ip: String, key: String): String? {
        val signed = actPrefs.getBoolean("v2:$ip", false)
        try {
            var r = get("http://$ip" + app.xo.dns.ActSign.path(key, System.currentTimeMillis() / 1000))
            if (r.v2 && r.code == 403 && r.time != null) {
                // this computer's clock is off: sign with the entry's own time
                r = get("http://$ip" + app.xo.dns.ActSign.path(key, r.time))
            }
            if (r.v2) {
                if (!signed) actPrefs.putBoolean("v2:$ip", true)
                return if (r.code == 403) "ورودی امضای فعال‌سازی را نپذیرفت (${r.code})" else answer(r.code)
            }
        } catch (e: Exception) {
            if (signed) return "به ورودی نرسیدیم (پورت ۸۰): ${e.javaClass.simpleName}"
        }
        if (signed) return "ورودی قبلاً فعال‌سازی امضاشده داشت و الان ندارد؛ کلید ساده فرستاده نشد (ممکن است کسی سر راه دستکاری کند)"
        // an older XRay One: the classic link
        return try {
            answer(get("http://$ip/xo-act/$key").code)
        } catch (e: Exception) {
            "به ورودی نرسیدیم (پورت ۸۰): ${e.javaClass.simpleName}"
        }
    }

    /**
     * Turns DNS on (or moves it to another entry). Returns at once. A session
     * that is already on is not put back first: [DnsGuard.apply] keeps the
     * original settings and only points the adapters elsewhere.
     */
    fun start(ip: String, key: String, name: String, hours: Int, tcp: Boolean) {
        scope?.cancel(); scope = null
        local?.stop(); local = null
        this.ip = ip; this.key = key; this.hours = hours.takeIf { it > 0 } ?: 24; forceTcp = tcp
        status.value = DnsStatus(starting = true, entry = ip, cfgName = name)
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = sc
        sc.launch {
            val err = activate(ip, key)
            if (err != null) { fail(err); return@launch }
            markActivated()
            try {
                val server = if (forceTcp) startLocal() else ip
                val r = guard.apply(server)
                status.update {
                    it.copy(on = true, starting = false, tcp = forceTcp, local = forceTcp, adapters = r.changed.map { a -> a.alias },
                        note = r.warnings().joinToString("\n"))
                }
            } catch (e: Exception) {
                fail(e.message ?: e.javaClass.simpleName); return@launch
            }
            Crash.mark("DNS on: $ip")
            sc.launch { // before XO-Unblock-Hours runs out
                val every = (DnsMode.hours * 3600_000L / 3).coerceIn(15 * 60_000L, 3 * 3600_000L)
                while (isActive) { delay(every); reactivate("زمان‌بندی") }
            }
            sc.launch { watchNetwork() }
            if (!forceTcp) sc.launch { watchUdp() }
        }
    }

    private fun fail(msg: String) {
        local?.stop(); local = null
        try { guard.restore() } catch (_: Exception) {}
        status.update { it.copy(starting = false, on = false, note = msg) }
        scope?.cancel(); scope = null
    }

    private fun startLocal(tcp: Boolean = forceTcp): String {
        val l = LocalDns(ip, tcp) { ok, viaTcp ->
            status.update { it.copy(queries = it.queries + 1, failed = it.failed + if (ok) 0 else 1, tcp = viaTcp) }
        }
        try { l.start() } catch (e: Exception) {
            throw IllegalStateException("پورت ۵۳ روی این کامپیوتر گرفته است؛ حالت TCP روشن نشد (${e.javaClass.simpleName})")
        }
        local = l
        return "127.0.0.1"
    }

    private fun markActivated() {
        status.update { it.copy(activated = true, until = System.currentTimeMillis() + hours * 3600_000L) }
    }

    private suspend fun reactivate(why: String) {
        for (i in 0 until 4) {
            val err = activate(ip, key)
            if (err == null) { markActivated(); status.update { it.copy(note = "") }; return }
            status.update { it.copy(note = "فعال‌سازی دوباره ($why) نشد: $err") }
            delay(3000L * (i + 1))
        }
    }

    /** A new network usually means a new public address: activate it, and give a newly connected adapter the entry too. */
    private suspend fun watchNetwork() {
        var last = NetWatch.signature()
        while (scope?.isActive == true) {
            delay(4000)
            val now = NetWatch.signature()
            if (now == last || now.isEmpty()) continue
            last = now
            delay(1500)
            local?.resetAuto()
            reactivate("شبکه عوض شد")
            try {
                guard.refresh(if (local != null) "127.0.0.1" else ip)
            } catch (_: Exception) {}
        }
    }

    /**
     * Windows asks the entry over UDP. When that stops working several times
     * in a row but TCP still does (the network blocks or hijacks UDP 53),
     * switch to X1's forwarder, which goes over TCP, like the Android app does.
     */
    private suspend fun watchUdp() {
        var fails = 0
        while (scope?.isActive == true && local == null) {
            delay(15_000)
            val q = app.xo.dns.DnsWire.queryA(app.xo.dns.DnsWire.CHECK_HOST)
            val udpOk = try { app.xo.dns.DnsWire.udp(ip, q, 3000) != null } catch (_: Exception) { false }
            if (udpOk) { fails = 0; continue }
            if (++fails < 3) continue
            val tcpOk = try { app.xo.dns.DnsWire.tcp(ip, q, 4000) != null } catch (_: Exception) { false }
            if (!tcpOk) { fails = 0; continue }
            try {
                // this network blocks UDP 53: the forwarder goes over TCP from the start
                val server = startLocal(tcp = true)
                val r = guard.apply(server)
                status.update { it.copy(tcp = true, local = true, note = (listOf("UDP 53 در این شبکه جواب نمی‌دهد؛ X1 به TCP رفت") + r.warnings()).joinToString("\n")) }
            } catch (e: Exception) {
                status.update { it.copy(note = e.message ?: "رفتن به TCP نشد") }
            }
            return
        }
    }

    private fun stopNow() {
        scope?.cancel(); scope = null
        local?.stop(); local = null
        if (guard.active || guard.hasBackup()) try { guard.restore() } catch (_: Exception) {}
    }

    /** Turns DNS off and puts the system DNS back. Blocking (a few seconds of netsh): call off the UI thread. */
    fun stop() {
        val was = status.value
        stopNow()
        status.value = DnsStatus(note = if (was.on) "" else was.note)
    }

    /** At start-up (and from the boot task): a DNS change left by a crash or power cut is put back. */
    fun recover(): Boolean {
        val ok = if (guard.hasBackup()) guard.restore() else true
        // 0.1.6: a damaged backup is kept aside, not used: say so on the DNS tab
        if (guard.badBackup != null && !status.value.on) status.update {
            it.copy(note = "فایل پشتیبان DNS خراب بود و کنار گذاشته شد؛ اگر نام سایت‌ها باز نمی‌شود، DNS کارت شبکه را در تنظیمات ویندوز روی خودکار بگذارید")
        }
        return ok
    }

    /** Everything off but nothing to restore (development on Linux). */
    private object NoDns : DnsSystem {
        override fun adapters() = listOf(AdapterDns(1, "dev", "{dev}"))
        override fun setV4(index: Int, servers: List<String>?) = true
        override fun addNrpt(server: String) = true
        override fun removeNrpt() = true
        override fun flush() {}
        override fun armBootRestore() = true
        override fun disarmBootRestore() {}
    }
}
