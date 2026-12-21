package app.xo.dns

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import app.xo.MainActivity
import app.xo.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

data class DnsStatus(
    val on: Boolean = false,
    val starting: Boolean = false,
    val entry: String = "",
    val cfgName: String = "",
    val activated: Boolean = false,
    val until: Long = 0,
    val note: String = "",
    val tcp: Boolean = false,
    val queries: Long = 0,
    val failed: Long = 0,
)

/**
 * DNS-only VPN: the phone's DNS server becomes 10.88.0.53, the only address
 * routed into the tunnel. Every lookup is sent on to the XRay One entry; all
 * other traffic stays on the normal network, untouched.
 */
class DnsVpnService : VpnService() {
    companion object {
        const val ACTION_START = "app.xo.dns.START"
        const val ACTION_STOP = "app.xo.dns.STOP"
        const val FAKE_DNS = "10.88.0.53"
        val status = MutableStateFlow(DnsStatus())

        fun start(ctx: Context, ip: String, key: String, name: String, hours: Int, tcp: Boolean) {
            val i = Intent(ctx, DnsVpnService::class.java).setAction(ACTION_START)
                .putExtra("ip", ip).putExtra("key", key).putExtra("name", name).putExtra("hours", hours).putExtra("tcp", tcp)
            ctx.startService(i)
        }


        fun stop(ctx: Context) {
            // nothing to stop: do not create the service just to tear it down
            if (!status.value.on && !status.value.starting) return
            try {
                ctx.startService(Intent(ctx, DnsVpnService::class.java).setAction(ACTION_STOP))
            } catch (_: Exception) {
                // not allowed from the background (Android 8+)
                status.value = DnsStatus()
            }
        }

        /**
         * Entries known to take signed activation (XRay One >= 0.28.5). Once one
         * has, the plain key is never sent to it again, so nobody on the path
         * can force the old form. Set by [app.xo.XoApp] in every process.
         */
        @Volatile var actPrefs: android.content.SharedPreferences? = null

        private class ActReply(val code: Int, val v2: Boolean, val time: Long?)

        private fun get(url: String): ActReply {
            val c = URL(url).openConnection() as HttpURLConnection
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
         * 0.4.9 (issue #1, finding 2): signed, one-time activation first; the
         * classic /xo-act/<key> only for an entry that has never answered it.
         */
        fun activate(ip: String, key: String): String? {
            val signed = actPrefs?.getBoolean("v2:$ip", false) == true
            try {
                var r = get("http://$ip" + ActSign.path(key, System.currentTimeMillis() / 1000))
                if (r.v2 && r.code == 403 && r.time != null) {
                    // the phone's clock is off: sign with the entry's own time
                    r = get("http://$ip" + ActSign.path(key, r.time))
                }
                if (r.v2) {
                    if (!signed) actPrefs?.edit()?.putBoolean("v2:$ip", true)?.apply()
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
    }

    private var tun: ParcelFileDescriptor? = null
    private var scope: CoroutineScope? = null
    private var reader: Thread? = null
    private val pool = Executors.newFixedThreadPool(8)
    private var netCb: ConnectivityManager.NetworkCallback? = null
    private var reactivateJob: Job? = null
    private val udpFails = AtomicInteger(0)

    @Volatile private var ip = ""
    @Volatile private var key = ""
    @Volatile private var hours = 24
    @Volatile private var forceTcp = false
    @Volatile private var autoTcp = false

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { shutdown(); stopSelf(); return START_NOT_STICKY }
            ACTION_START -> {
                shutdown()
                ip = intent.getStringExtra("ip") ?: ""
                key = intent.getStringExtra("key") ?: ""
                hours = intent.getIntExtra("hours", 0).takeIf { it > 0 } ?: 24
                forceTcp = intent.getBooleanExtra("tcp", false)
                val name = intent.getStringExtra("name") ?: ""
                Saved.prefs(this).edit().putString("last_ip", ip).putString("last_key", key).putString("last_name", name)
                    .putInt("last_hours", hours).putBoolean("last_tcp", forceTcp).apply()
                begin(name)
            }
            else -> {
                // restarted by the system: resume the last session
                val p = Saved.prefs(this)
                ip = p.getString("last_ip", "") ?: ""
                key = p.getString("last_key", "") ?: ""
                hours = p.getInt("last_hours", 24); forceTcp = p.getBoolean("last_tcp", false)
                if (ip.isEmpty()) { stopSelf(); return START_NOT_STICKY }
                begin(p.getString("last_name", "") ?: "")
            }
        }
        return START_STICKY
    }

    private fun begin(name: String) {
        status.value = DnsStatus(starting = true, entry = ip, cfgName = name)
        foreground(name)
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = sc
        sc.launch {
            val err = activate(ip, key)
            if (err != null) {
                status.update { it.copy(starting = false, on = false, note = err) }
                PrivateDns.restore(this@DnsVpnService)
                stopForegroundCompat(); stopSelf()
                return@launch
            }
            markActivated()
            if (!PrivateDns.takeOver(this@DnsVpnService)) {
                status.update { it.copy(note = "Private DNS گوشی روشن است و DNS را دور می‌زند") }
            }
            val b = Builder().setSession("X1 · $name")
                .addAddress("10.88.0.1", 32)
                .addDnsServer(FAKE_DNS)
                .addRoute(FAKE_DNS, 32)
                .setBlocking(true)
                .setConfigureIntent(PendingIntent.getActivity(this@DnsVpnService, 0, Intent(this@DnsVpnService, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) b.setMetered(false)
            val fd = try { b.establish() } catch (e: Exception) { null }
            if (fd == null) {
                status.update { it.copy(starting = false, on = false, note = "اجازه‌ی VPN داده نشد") }
                PrivateDns.restore(this@DnsVpnService)
                stopForegroundCompat(); stopSelf()
                return@launch
            }
            tun = fd
            status.update { it.copy(on = true, starting = false, tcp = forceTcp) }
            startReader(fd)
            watchNetwork()
            reactivateJob = sc.launch {
                val every = (hours * 3600_000L / 3).coerceIn(15 * 60_000L, 3 * 3600_000L)
                while (isActive) { delay(every); reactivate("زمان‌بندی") }
            }
        }
    }

    private fun markActivated() {
        status.update { it.copy(activated = true, until = System.currentTimeMillis() + hours * 3600_000L) }
    }

    private suspend fun reactivate(why: String) {
        for (i in 0 until 4) {
            val err = activate(ip, key)
            if (err == null) {
                markActivated(); status.update { it.copy(note = "") }; return
            }
            status.update { it.copy(note = "فعال‌سازی دوباره ($why) نشد: $err") }
            delay(3000L * (i + 1))
        }
    }

    private fun watchNetwork() {
        val cm = getSystemService(ConnectivityManager::class.java)
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            var first = true
            override fun onAvailable(network: Network) {
                if (first) { first = false; return }
                // a new network usually means a new public address: activate it
                autoTcp = false; udpFails.set(0)
                scope?.launch { delay(1500); reactivate("شبکه عوض شد") }
            }
        }
        try { cm.registerNetworkCallback(req, cb); netCb = cb } catch (_: Exception) {}
    }

    private fun startReader(fd: ParcelFileDescriptor) {
        val input = FileInputStream(fd.fileDescriptor)
        val output = FileOutputStream(fd.fileDescriptor)
        reader = Thread {
            val buf = ByteArray(32767)
            while (!Thread.currentThread().isInterrupted) {
                val n = try { input.read(buf) } catch (_: Exception) { break }
                if (n <= 0) continue
                val pkt = buf.copyOf(n)
                pool.execute { handle(pkt, output) }
            }
        }.apply { name = "xo-dns"; start() }
    }

    private fun handle(p: ByteArray, out: FileOutputStream) {
        if (p.size < 28 || (p[0].toInt() shr 4) != 4 || p[9].toInt() != 17) return
        val ihl = (p[0].toInt() and 0x0f) * 4
        if (p.size < ihl + 8) return
        val dport = ((p[ihl + 2].toInt() and 0xff) shl 8) or (p[ihl + 3].toInt() and 0xff)
        if (dport != 53) return
        val ulen = ((p[ihl + 4].toInt() and 0xff) shl 8) or (p[ihl + 5].toInt() and 0xff)
        val end = minOf(p.size, ihl + ulen)
        if (end <= ihl + 8) return
        val q = p.copyOfRange(ihl + 8, end)
        val r = forward(q)
        status.update { it.copy(queries = it.queries + 1, failed = it.failed + if (r == null) 1 else 0, tcp = forceTcp || autoTcp) }
        if (r == null) return
        val reply = buildReply(p, ihl, r)
        synchronized(out) { try { out.write(reply) } catch (_: Exception) {} }
    }

    private fun forward(q: ByteArray): ByteArray? {
        if (!(forceTcp || autoTcp)) {
            try {
                val r = DnsWire.udp(ip, q, 3000) { protect(it) }
                udpFails.set(0)
                if (r != null && (r.size < 3 || (r[2].toInt() and 0x02) == 0)) return r
            } catch (_: Exception) {
                // several UDP failures in a row: the network blocks or hijacks port 53/UDP
                if (udpFails.incrementAndGet() >= 3) autoTcp = true
            }
        }
        return try { DnsWire.tcp(ip, q, 5000) { protect(it) } } catch (_: Exception) { null }
    }

    private fun buildReply(req: ByteArray, ihl: Int, dns: ByteArray): ByteArray {
        val total = 20 + 8 + dns.size
        val o = ByteArray(total)
        o[0] = 0x45; o[2] = (total shr 8).toByte(); o[3] = total.toByte()
        o[6] = 0x40; o[8] = 64; o[9] = 17
        System.arraycopy(req, 16, o, 12, 4) // src = old dst
        System.arraycopy(req, 12, o, 16, 4) // dst = old src
        var sum = 0
        for (i in 0 until 20 step 2) sum += ((o[i].toInt() and 0xff) shl 8) or (o[i + 1].toInt() and 0xff)
        while (sum shr 16 != 0) sum = (sum and 0xffff) + (sum shr 16)
        val ck = sum.inv() and 0xffff
        o[10] = (ck shr 8).toByte(); o[11] = ck.toByte()
        o[20] = req[ihl + 2]; o[21] = req[ihl + 3]   // src port 53
        o[22] = req[ihl]; o[23] = req[ihl + 1]       // dst port = client's
        val ul = 8 + dns.size
        o[24] = (ul shr 8).toByte(); o[25] = ul.toByte()
        // UDP checksum 0 = none (allowed on IPv4)
        System.arraycopy(dns, 0, o, 28, dns.size)
        return o
    }

    private fun foreground(name: String) {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("xo", "X1", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, DnsVpnService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "xo") else @Suppress("DEPRECATION") Notification.Builder(this)
        val n = b.setSmallIcon(R.drawable.ic_stat).setContentTitle("تحریم‌شکن روشن است").setContentText(name)
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "خاموش", stop).build()).build()
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
            else startForeground(7, n)
        } catch (_: Exception) {
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
    }

    private fun shutdown() {
        reactivateJob?.cancel()
        scope?.cancel(); scope = null
        netCb?.let { try { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) } catch (_: Exception) {} }
        netCb = null
        reader?.interrupt(); reader = null
        try { tun?.close() } catch (_: Exception) {}
        tun = null
        PrivateDns.restore(this)
        stopForegroundCompat()
        status.update { DnsStatus(note = if (it.on) "" else it.note) }
    }

    override fun onRevoke() {
        // another VPN (for example the WireGuard tab) took over
        shutdown(); stopSelf()
    }

    override fun onDestroy() {
        shutdown()
        pool.shutdownNow()
        super.onDestroy()
    }
}
