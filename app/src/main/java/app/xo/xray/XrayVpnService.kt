package app.xo.xray

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import app.xo.MainActivity
import app.xo.R
import app.xo.dns.Saved
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicBoolean

data class XrayStatus(
    val on: Boolean = false,
    val starting: Boolean = false,
    val cfgId: String = "",
    val cfgName: String = "",
    val server: String = "",
    val socksPort: Int = 0,
    val iranDirect: Boolean = true,
    val note: String = "",
)

/**
 * Full VPN on Xray-core (2dust's AndroidLibXrayLite). The VpnService makes a
 * TUN for all IPv4/IPv6 traffic and hands its fd to Xray's own "tun" inbound
 * (CoreController.startLoop(config, fd), the same way v2rayNG runs its
 * xray-tun mode). This app is left out of the TUN, so Xray's own sockets to
 * the server go straight out instead of looping back in.
 */
class XrayVpnService : VpnService() {
    companion object {
        const val ACTION_START = "app.xo.xray.START"
        const val ACTION_STOP = "app.xo.xray.STOP"
        private const val NOTIF_ID = 8
        val status = MutableStateFlow(XrayStatus())

        @Volatile private var controller: CoreController? = null
        private val envReady = AtomicBoolean(false)

        /** [outbound] is the proxy outbound JSON from [XrayConfig.outbound]. */
        fun start(ctx: Context, cfgId: String, name: String, server: String, outbound: String, iranDirect: Boolean) {
            ctx.startService(
                Intent(ctx, XrayVpnService::class.java).setAction(ACTION_START)
                    .putExtra("id", cfgId).putExtra("name", name).putExtra("server", server)
                    .putExtra("outbound", outbound).putExtra("iran", iranDirect)
            )
        }

        fun stop(ctx: Context) {
            if (!status.value.on && !status.value.starting) return
            try {
                ctx.startService(Intent(ctx, XrayVpnService::class.java).setAction(ACTION_STOP))
            } catch (_: Exception) {
                // not allowed from the background (Android 8+): nothing is running in this process anyway
                status.value = XrayStatus()
            }
        }

        /** Real delay through the running core (ms), or -1. Blocking: call off the main thread. */
        fun measure(): Int = try {
            val c = controller
            if (c == null || !c.isRunning) -1 else c.measureDelay(DELAY_URL).toInt().takeIf { it > 0 } ?: -1
        } catch (_: Throwable) {
            -1
        }

        private const val NO_GEO = "فایل‌های geo پیدا نشد؛ فقط دامنه‌های .ir و شبکه‌ی داخلی مستقیم می‌روند"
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

        fun version(): String = try { Libv2ray.checkVersionX() } catch (e: Throwable) { e.message ?: "?" }

        /** Xray's asset dir: initCoreEnv points the core here, and geoip.dat/geosite.dat must be real files in it. */
        fun assetDir(ctx: Context): File = ctx.applicationContext.getDir("xray", Context.MODE_PRIVATE)

        /** Loads the Go library once and points Xray at [assetDir]. */
        fun initEnv(ctx: Context) {
            if (envReady.get()) return
            synchronized(envReady) {
                if (envReady.get()) return
                go.Seq.setContext(ctx.applicationContext)
                Libv2ray.initCoreEnv(assetDir(ctx).absolutePath, "")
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

    private var tun: ParcelFileDescriptor? = null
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
                val p = Saved.prefs(this).edit()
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
                val p = Saved.prefs(this)
                val out = p.getString("x_out", "") ?: ""
                if (out.isEmpty()) { stopSelf(); return START_NOT_STICKY }
                begin(p.getString("x_id", "") ?: "", p.getString("x_name", "") ?: "", p.getString("x_server", "") ?: "", out, p.getBoolean("x_iran", true))
            }
        }
        return START_STICKY
    }

    private fun begin(id: String, name: String, server: String, outbound: String, iranDirect: Boolean) {
        shutdown()
        status.value = XrayStatus(starting = true, cfgId = id, cfgName = name, server = server, iranDirect = iranDirect)
        foreground(name)
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = sc
        sc.launch {
            try {
                val geo = prepareGeo(this@XrayVpnService)
                initEnv(this@XrayVpnService)
                val port = freePort()
                val b = Builder().setSession("X1 · $name")
                    .setMtu(1500)
                    .addAddress("10.89.0.1", 30)
                    .addRoute("0.0.0.0", 0)
                    .addDnsServer("10.89.0.2")
                    .setConfigureIntent(PendingIntent.getActivity(this@XrayVpnService, 0, Intent(this@XrayVpnService, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
                try {
                    // IPv6 too, so it cannot leak past the tunnel
                    b.addAddress("fd89::1", 126); b.addRoute("::", 0)
                } catch (_: Exception) {}
                // Xray's own sockets must not come back into the TUN
                try { b.addDisallowedApplication(packageName) } catch (_: Exception) {}
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) b.setMetered(false)
                val fd = b.establish() ?: throw Exception("اجازه‌ی VPN داده نشد")
                tun = fd
                val c = controller ?: Libv2ray.newCoreController(callback).also { controller = it }
                var note = ""
                try {
                    c.startLoop(XrayConfig.full(org.json.JSONObject(outbound), iranDirect, port, geo = geo), fd.fd)
                } catch (e: Throwable) {
                    // the geo files are still missing or unreadable: start without the geo rules rather than not at all
                    if (!geo || !XrayConfig.isGeoError(e.message)) throw e
                    c.startLoop(XrayConfig.full(org.json.JSONObject(outbound), iranDirect, port, geo = false), fd.fd)
                    if (iranDirect) note = NO_GEO
                }
                if (!geo && iranDirect) note = NO_GEO
                if (!c.isRunning) throw Exception("موتور Xray روشن نشد")
                status.update { it.copy(on = true, starting = false, socksPort = port, note = note) }
            } catch (e: Throwable) {
                val msg = e.message ?: e.javaClass.simpleName
                stopCore()
                status.value = XrayStatus(note = "وصل نشد: $msg")
                stopForegroundCompat(); stopSelf()
            }
        }
    }

    private fun stopCore() {
        try { controller?.let { if (it.isRunning) it.stopLoop() } } catch (_: Throwable) {}
        try { tun?.close() } catch (_: Exception) {}
        tun = null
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
        scope?.cancel(); scope = null
        stopCore()
        stopForegroundCompat()
        status.update { XrayStatus(note = if (it.on) "" else it.note, iranDirect = it.iranDirect) }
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
