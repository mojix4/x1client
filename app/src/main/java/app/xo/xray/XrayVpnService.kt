package app.xo.xray

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import app.xo.Alerts
import android.os.ParcelFileDescriptor
import app.xo.MainActivity
import app.xo.R
import app.xo.data.Split
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.io.File
import java.net.Inet4Address
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full VPN on Xray-core (2dust's AndroidLibXrayLite). The VpnService makes a
 * TUN for all IPv4/IPv6 traffic and hands its fd to Xray's own "tun" inbound
 * (CoreController.startLoop(config, fd), the same way v2rayNG runs its
 * xray-tun mode). This app is left out of the TUN, so Xray's own sockets to
 * the server go straight out instead of looping back in.
 *
 * 0.4.5: runs in its own ":vpn" process (see the manifest), like WireGuard in
 * ":wg". A native crash of the Go core (libgojni) then takes down only this
 * process, not the UI. The UI never touches this class's state: it gets the
 * status by broadcast ([XrayIpc.ACTION_STATUS]) and the status file, and asks
 * for pings through [XrayCtl]. Settings and learned sites are read from
 * xo.json (read-only); newly learned sites go back through [XrayIpc.PENDING_FILE].
 */
class XrayVpnService : VpnService() {
    /**
     * 0.4.9 (issue #1, finding 11): a fresh service has no core running yet,
     * so a DNS log left by a killed ":vpn" process is stale: delete it.
     */
    override fun onCreate() {
        super.onCreate()
        try { File(noBackupFilesDir, "xray-dns.log").delete() } catch (_: Throwable) {}
    }

    companion object {
        const val ACTION_START = "app.xo.xray.START"
        const val ACTION_STOP = "app.xo.xray.STOP"
        private const val NOTIF_ID = 8
        /** This process's copy; the UI's is [Xray.status]. */
        val status = MutableStateFlow(XrayStatus())

        @Volatile private var controller: CoreController? = null
        private val envReady = AtomicBoolean(false)

        /** Real delay through the running core (ms), or -1. Blocking: call off the main thread. */
        fun measure(): Int = try {
            val c = controller
            if (c == null || !c.isRunning) -1 else c.measureDelay(DELAY_URL).toInt().takeIf { it > 0 } ?: -1
        } catch (_: Throwable) {
            -1
        }

        /** 0.4.9 (issue #1, finding 8). */
        private const val NO_V6 = "مسیر IPv6 روی این گوشی ساخته نشد؛ ترافیک IPv6 ممکن است بیرون از VPN برود. «Block connections without VPN» یا خاموش کردن IPv6 جلویش را می‌گیرد."
        private const val NO_GEO = "فایل‌های geo پیدا نشد؛ فقط شبکه‌ی داخلی (و فهرست «همیشه مستقیم») مستقیم می‌رود"
        const val DELAY_URL = "https://www.gstatic.com/generate_204"

        /**
         * v2rayNG's "real delay" for one share link: a throwaway core with only
         * this outbound, then GET generate_204 through it (the library does two
         * requests on one kept-alive connection and returns the faster, i.e. the
         * warm one). -1 when it fails. Blocking: call off the main thread.
         */
        fun realDelay(ctx: Context, outbound: org.json.JSONObject): Int = try {
            initEnv(ctx)
            Libv2ray.measureOutboundDelay(XrayConfig.forDelay(outbound), DELAY_URL).toInt().takeIf { it > 0 } ?: -1
        } catch (_: Throwable) {
            -1
        }

        fun version(ctx: Context): String = try { initEnv(ctx); Libv2ray.checkVersionX() } catch (e: Throwable) { e.message ?: "?" }

        /** Xray's asset dir: initCoreEnv points the core here, and geoip.dat/geosite.dat must be real files in it. */
        fun assetDir(ctx: Context): File = ctx.applicationContext.getDir("xray", Context.MODE_PRIVATE)

        /** Loads the Go library once and points Xray at [assetDir]. */
        fun initEnv(ctx: Context) {
            if (envReady.get()) return
            synchronized(envReady) {
                if (envReady.get()) return
                go.Seq.setContext(ctx.applicationContext)
                Libv2ray.initCoreEnv(assetDir(ctx).absolutePath, "")
                // 0.4.5: loading the Go library pointed stderr at logcat; point it back at our file
                app.xo.Crash.captureStderr(ctx, fresh = false)
                envReady.set(true)
            }
        }

        /**
         * Copies geoip.dat and geosite.dat from the APK's assets (they come in
         * libv2ray.aar) into [assetDir]: newer Xray opens them with stat/mmap by
         * path, so the library's "read from APK assets" fallback never applies.
         * Done on first run and whenever the app is updated. True when both
         * files are there afterwards.
         */
        @Synchronized
        fun prepareGeo(ctx: Context): Boolean {
            val dir = assetDir(ctx)
            val stampFile = File(dir, ".x1-geo")
            val stamp = try {
                val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
                @Suppress("DEPRECATION") val code = if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
                "$code|${pi.lastUpdateTime}"
            } catch (_: Exception) { "?" }
            val old = try { stampFile.readText() } catch (_: Exception) { "" }
            var ok = true
            for (name in XrayConfig.GEO_FILES) {
                val f = File(dir, name)
                if (old == stamp && f.length() > 0) continue
                try {
                    val tmp = File(dir, "$name.tmp")
                    ctx.assets.open(name).use { inp -> tmp.outputStream().use { inp.copyTo(it, 1 shl 16) } }
                    if (tmp.length() == 0L || !tmp.renameTo(f)) { tmp.delete(); ok = false }
                } catch (_: Exception) {
                    ok = false
                }
            }
            if (ok) try { stampFile.writeText(stamp) } catch (_: Exception) {}
            return XrayConfig.GEO_FILES.all { File(dir, it).length() > 0 }
        }

        private fun freePort(): Int = try { ServerSocket(0).use { it.localPort } } catch (_: Exception) { 10808 }
    }

    /** Own preferences file: SharedPreferences are not safe to write from two processes, and "xo" belongs to the UI. */
    private fun prefs() = getSharedPreferences(XrayIpc.PREFS, MODE_PRIVATE)

    /** Sets this process's status and tells the UI. */
    private fun set(s: XrayStatus) {
        status.value = s
        XrayIpc.publish(this, s)
    }

    private var tun: ParcelFileDescriptor? = null

    /**
     * Follows the phone's real network (Wi-Fi <-> mobile data, a new cell):
     * the VPN is told which network it runs over, as v2rayNG does, so Android
     * keeps the VPN usable and its "internet" state right after a switch.
     */
    private var netCb: ConnectivityManager.NetworkCallback? = null

    private fun watchNetwork() {
        if (netCb != null || Build.VERSION.SDK_INT < 28) return
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { try { setUnderlyingNetworks(arrayOf(network)) } catch (_: Throwable) {} }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { try { setUnderlyingNetworks(arrayOf(network)) } catch (_: Throwable) {} }
            override fun onLost(network: Network) { try { setUnderlyingNetworks(null) } catch (_: Throwable) {} }
        }
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build()
        try { cm.requestNetwork(req, cb); netCb = cb } catch (_: Throwable) {}
    }

    private fun unwatchNetwork() {
        val cb = netCb ?: return
        netCb = null
        try { getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } catch (_: Throwable) {}
    }
    private var scope: CoroutineScope? = null

    private val callback = object : CoreCallbackHandler {
        override fun startup(): Long = 0
        override fun shutdown(): Long = 0
        override fun onEmitStatus(p0: Long, p1: String?): Long = 0
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> { shutdown(); stopSelf(); return START_NOT_STICKY }
            ACTION_START -> {
                val p = prefs().edit()
                p.putString("x_id", intent.getStringExtra("id")).putString("x_name", intent.getStringExtra("name"))
                    .putString("x_server", intent.getStringExtra("server")).putString("x_out", intent.getStringExtra("outbound"))
                    .putBoolean("x_iran", intent.getBooleanExtra("iran", true)).apply()
                begin(
                    intent.getStringExtra("id") ?: "", intent.getStringExtra("name") ?: "", intent.getStringExtra("server") ?: "",
                    intent.getStringExtra("outbound") ?: "", intent.getBooleanExtra("iran", true)
                )
            }
            else -> {
                // restarted by the system (or always-on VPN): resume the last session
                val p = prefs()
                val out = p.getString("x_out", "") ?: ""
                if (out.isEmpty()) { stopSelf(); return START_NOT_STICKY }
                begin(p.getString("x_id", "") ?: "", p.getString("x_name", "") ?: "", p.getString("x_server", "") ?: "", out, p.getBoolean("x_iran", true))
            }
        }
        return START_STICKY
    }

    private fun begin(id: String, name: String, server: String, outbound: String, iranDirect: Boolean) {
        // 0.4.6: a session already up is replaced in place. Its TUN stays until the
        // new one is made, so the phone never falls back to the real network in between.
        val prevTun = tun
        tun = null
        scope?.cancel(); scope = null
        val lastLearn = learner
        learner = null
        if (prevTun == null) stopCore()
        set(XrayStatus(starting = true, cfgId = id, cfgName = name, server = server, iranDirect = iranDirect))
        foreground(name)
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = sc
        sc.launch {
            try {
                // what the old session learned is saved before its log is reset
                if (lastLearn != null) try { lastLearn() } catch (_: Throwable) {}
                val geo = prepareGeo(this@XrayVpnService)
                initEnv(this@XrayVpnService)
                // read before the TUN is up: the phone network's own resolvers answer Iranian names
                val localDns = XrayConfig.localDns(networkDns())
                // 0.4.5: this process only reads xo.json; the UI owns it
                val st = app.xo.data.Store.read(File(filesDir, "xo.json"))
                val ov = try { XrayConfig.Overrides.of(st.alwaysVpn, st.alwaysDirect) } catch (_: Throwable) { XrayConfig.Overrides() }
                // 0.4.4: learned Iranian sites go to the Iranian resolver; new ones are learned from the tunnel's answers.
                // Sites learned in an earlier session that the UI has not taken in yet are newer than xo.json.
                val now = System.currentTimeMillis()
                val base = XrayIpc.readPending(this@XrayVpnService) ?: st.learnedIr
                learnedNow = LearnedIr.prune(base, now)
                val learnOn = st.learnIr && iranDirect && geo
                val learned = if (learnOn) LearnedIr.forConfig(learnedNow, now, ov) else emptyList()
                val irSet = if (learnOn) GeoIp.load(File(assetDir(this@XrayVpnService), "geoip.dat")) else null
                val log = if (irSet != null && irSet.size > 0) File(noBackupFilesDir, "xray-dns.log").also { it.delete() } else null
                val port = freePort()
                fun cfg(g: Boolean) = XrayConfig.full(org.json.JSONObject(outbound), iranDirect, port, geo = g, overrides = ov, localDns = localDns,
                    learned = if (g) learned else emptyList(), accessLog = if (g) log?.absolutePath else null)
                val b = Builder().setSession("X1 · $name")
                    .setMtu(1500)
                    .addAddress("10.89.0.1", 30)
                    .addRoute("0.0.0.0", 0)
                    .addDnsServer("10.89.0.2")
                    .setConfigureIntent(PendingIntent.getActivity(this@XrayVpnService, 0, Intent(this@XrayVpnService, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
                var v6 = true
                try {
                    // IPv6 too, so it cannot leak past the tunnel
                    b.addAddress("fd89::1", 126); b.addRoute("::", 0)
                } catch (_: Exception) { v6 = false }
                // Xray's own sockets must not come back into the TUN.
                // 0.5.7 split tunnel: ONLY = just these apps in the TUN (X1 is not one of them, so it stays out);
                // EXCEPT = X1 and these apps out. Allowed and disallowed cannot be mixed. An app no longer installed is skipped.
                val split = st.split
                var allowed = 0
                if (split.active && split.mode == Split.Mode.ONLY) {
                    for (p in split.apps) if (p != packageName) try { b.addAllowedApplication(p); allowed++ } catch (_: Exception) {}
                }
                if (allowed == 0) {
                    try { b.addDisallowedApplication(packageName) } catch (_: Exception) {}
                    if (split.active && split.mode == Split.Mode.EXCEPT)
                        for (p in split.apps) if (p != packageName) try { b.addDisallowedApplication(p) } catch (_: Exception) {}
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) b.setMetered(false)
                val fd = b.establish() ?: throw Exception("اجازه‌ی VPN داده نشد")
                // the new TUN now holds the routes: stop the old core and close its TUN
                if (prevTun != null) {
                    try { controller?.let { if (it.isRunning) it.stopLoop() } } catch (_: Throwable) {}
                    try { prevTun.close() } catch (_: Exception) {}
                }
                tun = fd
                val c = controller ?: Libv2ray.newCoreController(callback).also { controller = it }
                var note = ""
                try {
                    c.startLoop(cfg(geo), fd.fd)
                } catch (e: Throwable) {
                    // the geo files are still missing or unreadable: start without the geo rules rather than not at all
                    if (!geo || !XrayConfig.isGeoError(e.message)) throw e
                    c.startLoop(cfg(false), fd.fd)
                    if (iranDirect) note = NO_GEO
                }
                if (!geo && iranDirect) note = NO_GEO
                if (!c.isRunning) throw Exception("موتور Xray روشن نشد")
                val shown = if (v6) note else listOf(note, NO_V6).filter { it.isNotEmpty() }.joinToString("\n")
                val lock = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && try { isLockdownEnabled } catch (_: Throwable) { false }
                set(status.value.copy(on = true, starting = false, socksPort = port, note = shown, lockdown = lock))
                watchNetwork()
                if (log != null && irSet != null && note.isEmpty()) {
                    val lc = LearnedIr.Ctx(XrayConfig.REMOTE_DNS.toSet(), localDns.toSet(), irSet, ov)
                    learner = { drain(log, lc) }
                    // battery-light: one small file read a minute
                    sc.launch { while (true) { kotlinx.coroutines.delay(60_000); learner?.invoke() } }
                }
            } catch (e: Throwable) {
                val msg = e.message ?: e.javaClass.simpleName
                // 0.4.9: a running session was being replaced and failed: say loudly that the VPN is off
                if (prevTun != null) Alerts.vpnDropped(this@XrayVpnService, status.value.lockdown)
                if (prevTun != null && tun == null) {
                    try { controller?.let { if (it.isRunning) it.stopLoop() } } catch (_: Throwable) {}
                    try { prevTun.close() } catch (_: Exception) {}
                }
                stopCore()
                set(XrayStatus(iranDirect = iranDirect, note = "وصل نشد: $msg"))
                stopForegroundCompat(); stopSelf()
            }
        }
    }

    /** IPv4 DNS servers of the non-VPN networks (default network first). Empty when unknown. */
    private fun networkDns(): List<String> = try {
        val cm = getSystemService(ConnectivityManager::class.java)
        @Suppress("DEPRECATION") val all = cm.allNetworks.toList()
        val nets = (listOfNotNull(cm.activeNetwork) + all).distinct().filter { n ->
            val c = cm.getNetworkCapabilities(n)
            c != null && !c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
        nets.flatMap { cm.getLinkProperties(it)?.dnsServers ?: emptyList() }
            .filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
    } catch (_: Throwable) {
        emptyList()
    }

    /** Last read of the DNS log before the core stops (0.4.4). */
    @Volatile private var learner: (() -> Unit)? = null

    /** This session's learned sites (0.4.5: kept here, handed to the UI through [XrayIpc.PENDING_FILE]). */
    @Volatile private var learnedNow: List<LearnedSite> = emptyList()

    /** Reads and empties Xray's DNS log, then updates the learned Iranian sites. */
    private fun drain(log: File, ctx: LearnedIr.Ctx) = synchronized(this) {
        val text = try {
            if (log.length() == 0L) return@synchronized
            java.io.RandomAccessFile(log, "rw").use { f ->
                // Xray appends (O_APPEND), so emptying the file is safe while it runs
                val n = f.length().coerceAtMost(4L shl 20).toInt()
                val b = ByteArray(n); f.readFully(b); f.setLength(0); String(b)
            }
        } catch (_: Throwable) { return@synchronized }
        val answers = text.lineSequence().filter { it.contains(" -> [") }.mapNotNull { LearnedIr.parse(it) }.distinct().toList()
        if (answers.isEmpty()) return@synchronized
        val now = System.currentTimeMillis()
        val cur = learnedNow
        val next = LearnedIr.observe(cur, answers, ctx, now)
        if (next !== cur) {
            learnedNow = next
            XrayIpc.writePending(this, next)
        }
    }

    private fun stopCore() {
        learner?.let { l -> learner = null; try { l() } catch (_: Throwable) {} }
        try { controller?.let { if (it.isRunning) it.stopLoop() } } catch (_: Throwable) {}
        try { tun?.close() } catch (_: Exception) {}
        tun = null
        try { File(noBackupFilesDir, "xray-dns.log").delete() } catch (_: Throwable) {}
    }

    private fun foreground(name: String) {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("xo", "X1", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 2, Intent(this, XrayVpnService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "xo") else @Suppress("DEPRECATION") Notification.Builder(this)
        val n = b.setSmallIcon(R.drawable.ic_stat).setContentTitle("VPN روشن است").setContentText(name)
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, "خاموش", stop).build()).build()
        try {
            if (Build.VERSION.SDK_INT >= 34) startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
            else startForeground(NOTIF_ID, n)
        } catch (_: Exception) {
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
    }

    private fun shutdown() {
        unwatchNetwork()
        scope?.cancel(); scope = null
        stopCore()
        stopForegroundCompat()
        val it = status.value
        set(XrayStatus(note = if (it.on) "" else it.note, iranDirect = it.iranDirect))
    }

    override fun onRevoke() {
        // another VPN (the DNS or WireGuard tab, or another app) took over
        shutdown(); stopSelf()
    }

    override fun onDestroy() {
        shutdown()
        super.onDestroy()
    }
}
