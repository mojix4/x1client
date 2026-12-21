package app.xo

import android.Manifest
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.collectAsState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import app.xo.data.Update
import app.xo.data.Cfg
import app.xo.data.Split
import app.xo.data.Ribbon
import app.xo.data.Store
import app.xo.dns.DnsVpnService
import app.xo.ui.DnsScreen
import app.xo.ui.Vazir
import app.xo.ui.Vm
import app.xo.ui.WgScreen
import app.xo.ui.VpnScreen
import app.xo.ui.XoTabBar
import app.xo.ui.Xo
import app.xo.ui.XoTheme
import app.xo.wg.Wg
import app.xo.dns.Saved
import app.xo.xray.XrayConfig
import app.xo.xray.Xray
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    private var afterVpn: (() -> Unit)? = null
    private val vpnAsk = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val go = afterVpn; afterVpn = null
        if (r.resultCode == RESULT_OK) go?.invoke() else vm.toast("بدون اجازه‌ی VPN نمی‌شود DNS، VPN یا وایرگارد را روشن کرد")
        vm.dnsBusy = false; vm.vpnBusy = false
    }
    private val notifAsk = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
    lateinit var vm: Vm

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(Xo.Bg.toArgb()), SystemBarStyle.dark(Xo.Bg.toArgb()))
        val app = application as XoApp
        vm = VmImpl(app.store, app.wg)
        vm.iranDirect = Saved.prefs(this).getBoolean("iran_direct", true)
        vm.sortByPing = Saved.prefs(this).getBoolean("sort_by_ping", true)
        vm.usageChart = Saved.prefs(this).getBoolean("usage_chart", true)
        vm.autoPingMin = Saved.prefs(this).getInt("auto_ping_min", 0)
        vm.autoAnyIp = Saved.prefs(this).getBoolean("auto_any_ip", false)
        try {
            val j = org.json.JSONObject(Saved.prefs(this).getString("exit_ips", "{}") ?: "{}")
            j.keys().forEach { k -> vm.exitIps[k] = j.getString(k) }
        } catch (_: Exception) {}
        if (Build.VERSION.SDK_INT >= 33) notifAsk.launch(Manifest.permission.POST_NOTIFICATIONS)
        val crash = try { Crash.take(this) } catch (_: Throwable) { null }
        lifecycleScope.launch { try { vm.wg.sync() } catch (_: Throwable) {} }
        vm.startAutoPing()
        // 0.5.3: pings kept across screens and restarts; usage of each sub kept fresh
        vm.keepPings(Saved.prefs(this).getString("pings", "{}")) { Saved.prefs(this).edit().putString("pings", it).apply() }
        vm.startUsage()
        // 0.5.0: a quiet look for a new version, at most once a day
        val lastCheck = Saved.prefs(this).getLong("update_check", 0)
        if (System.currentTimeMillis() - lastCheck > 24 * 3600_000L) {
            Saved.prefs(this).edit().putLong("update_check", System.currentTimeMillis()).apply()
            vm.checkUpdate(silent = true)
        }
        setContent { XoTheme { Root(vm, crash, onExit = ::exitAll) } }
    }

    private fun withVpn(go: () -> Unit) {
        val i: Intent? = try { VpnService.prepare(this) } catch (e: Exception) {
            vm.toast("اجازه‌ی VPN گرفته نشد: ${e.message ?: e.javaClass.simpleName}"); vm.dnsBusy = false; vm.vpnBusy = false; return
        }
        if (i == null) vm.safe { go() } else {
            afterVpn = { vm.safe { go() } }
            try { vpnAsk.launch(i) } catch (e: Exception) {
                afterVpn = null; vm.dnsBusy = false; vm.vpnBusy = false
                vm.toast("صفحه‌ی اجازه‌ی VPN باز نشد: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    /** Turns everything off (settings go back) and closes the app. */
    private fun exitAll() {
        vm.safe { DnsVpnService.stop(this) }
        vm.safe { Xray.stop(this) }
        lifecycleScope.launch { try { vm.wg.down() } catch (_: Throwable) {}; finishAndRemoveTask() }
    }

    inner class VmImpl(override val store: Store, override val wg: Wg) : Vm() {
        /** 0.5.0: GitHub through the VPN when it is on (X1 itself is outside its own tunnel). */
        private fun updateProxy(): java.net.Proxy? {
            val xs = Xray.status.value
            return if (xs.on && xs.socksPort > 0) java.net.Proxy(java.net.Proxy.Type.SOCKS, java.net.InetSocketAddress("127.0.0.1", xs.socksPort)) else null
        }

        override fun checkUpdate(silent: Boolean) {
            if (updateBusy) return
            updateBusy = true
            if (!silent) updateNote = ""
            lifecycleScope.launch {
                // the snackbar is not there yet right after start
                if (silent) kotlinx.coroutines.delay(4000)
                try {
                    val r = withContext(Dispatchers.IO) { Update.viaVpn(updateProxy()) { p -> Update.latest(Regex("^v\\d"), ".apk", p) } }
                    if (r != null && Update.newer(r.version, BuildConfig.VERSION_NAME)) {
                        updateRel = r
                        updateNote = "نسخه‌ی ${r.version} آمده است" + (r.notes.lineSequence().firstOrNull { it.isNotBlank() }?.let { ": ${it.take(120)}" } ?: "")
                        if (silent) toast("نسخه‌ی تازه‌ی X1 (${r.version}) آمده؛ از تنظیمات نصبش کنید")
                    } else if (!silent) updateNote = "X1 به‌روز است (${BuildConfig.VERSION_NAME})"
                } catch (e: Exception) {
                    if (!silent) updateNote = "بررسی نشد: ${e.message ?: e.javaClass.simpleName}"
                } finally { updateBusy = false }
            }
        }

        /** 0.5.6: X1 is outside its own Xray VPN, so "without" is simply the phone's own network. */
        override val updateTwoWays: Boolean get() = updateProxy() != null

        override fun installUpdate(viaVpn: Boolean) {
            val r = updateRel ?: return
            if (updatePct >= 0) return
            // Android 8+: X1 needs "install unknown apps" once
            if (Build.VERSION.SDK_INT >= 26 && !packageManager.canRequestPackageInstalls()) {
                toast("اجازه‌ی «نصب برنامه‌های ناشناس» را برای X1 روشن کنید و دوباره «نصب» را بزنید")
                try {
                    startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:$packageName")))
                } catch (_: Exception) {}
                return
            }
            updatePct = 0
            val px = if (viaVpn) updateProxy() else null
            updateNote = if (px != null) "دانلود از راه VPN…" else if (updateTwoWays) "دانلود بدون VPN…" else "دانلود مستقیم (VPN خاموش است)…"
            lifecycleScope.launch {
                try {
                    val f = java.io.File(java.io.File(cacheDir, "updates"), "X1-${r.version}.apk")
                    withContext(Dispatchers.IO) {
                        f.parentFile?.listFiles()?.forEach { if (it.name != f.name) it.delete() }
                        Update.download(r, f, px) { p -> runOnUiThread { updatePct = p } }
                    }
                    val uri = androidx.core.content.FileProvider.getUriForFile(this@MainActivity, "$packageName.files", f)
                    startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
                    updateNote = "نصب‌کننده‌ی اندروید باز شد"
                } catch (e: Exception) {
                    updateNote = "دانلود نشد: ${e.message ?: e.javaClass.simpleName}"
                } finally { updatePct = -1 }
            }
        }

        /** A failure inside a connect or ping shows its text instead of closing the app. */
        private val onError = kotlinx.coroutines.CoroutineExceptionHandler { _, e ->
            dnsBusy = false; vpnBusy = false
            toast("خطا: ${e.message ?: e.javaClass.simpleName}")
        }

        override fun launch(block: suspend CoroutineScope.() -> Unit) { lifecycleScope.launch(onError, block = block) }

        override suspend fun realDelay(c: Cfg): Int {
            val out = try { XrayConfig.outbound(c.raw) } catch (_: Exception) { return Int.MIN_VALUE }
            // 0.4.5: measured in the ":vpn" process; the UI process never loads the Go core
            return Xray.realDelay(out)
        }

        override suspend fun entryIp(c: Cfg): String? = withContext(Dispatchers.IO) {
            if (c.host.matches(Regex("""\d+\.\d+\.\d+\.\d+"""))) c.host else Store.resolve4(c.host)
        }

        override fun startDns(tcp: Boolean, auto: Boolean) = safe {
            Crash.mark(this@MainActivity, "DNS connect")
            if (auto) { startAuto(tcp); return@safe }
            // nothing selected: the fastest measured config, else the first one
            val (r, first) = store.cfg(store.state.value.selected)
                ?: autoPick(vpn = false)?.let { c -> store.select(c.id); toast("انتخاب خودکار: «${c.name}»"); store.cfg(c.id) }
                ?: run { toast("هنوز ساب یا کانفیگی اضافه نکرده‌اید"); return@safe }
            dnsBusy = true
            launch {
                // probe from the phone's own network: a WireGuard tunnel still up would
                // activate the server's address instead and hide a blocked entry
                if (wg.status.value.upId.isNotEmpty()) wg.down()
                var why = ""
                // the chosen config first, then the rest of its ribbon: the first entry that activates and answers wins
                val tried = HashSet<String>()
                var pick: Pair<Cfg, String>? = null
                for (c in listOf(first) + r.configs.filter { it.id != first.id }) {
                    val ip = entryIp(c) ?: continue
                    if (!tried.add(ip + "|" + c.key)) continue
                    if (tried.size > 8) break
                    val err = app.xo.dns.Tests.entryWorks(ip, c.key, tcp)
                    if (err == null) { pick = c to ip; break } else why = "$ip: $err"
                }
                val (c, ip) = pick ?: run {
                    toast(if (tried.isEmpty()) "آدرس ${first.host} پیدا نشد" else "${tried.size} ورودی امتحان شد و هیچ‌کدام وصل نشد. آخرین خطا — $why" + entryHint(why))
                    dnsBusy = false; return@launch
                }
                if (c.id != first.id) { store.select(c.id); toast("«${first.name}» جواب نداد؛ وصل شد به «${c.name}»") }
                if (wg.status.value.upId.isNotEmpty()) wg.down()
                withVpn {
                    Xray.stop(this@MainActivity)
                    DnsVpnService.start(this@MainActivity, ip, c.key, "${r.name} · ${c.name}", r.hours, tcp)
                    dnsBusy = false
                }
            }
        }

        /** Auto: every entry of every ribbon, fastest DNS answer first; the first that activates wins. */
        private fun startAuto(tcp: Boolean) {
            val all = store.state.value.ribbons.flatMap { r -> r.configs.map { r to it } }
            if (all.isEmpty()) { toast("هنوز ساب یا کانفیگی اضافه نکرده‌اید"); return }
            dnsBusy = true
            launch {
                if (wg.status.value.upId.isNotEmpty()) wg.down()
                var why = ""
                val cands = withContext(Dispatchers.IO) {
                    coroutineScope {
                        // one probe per entry address; the activation key comes from its first config
                        val gate = kotlinx.coroutines.sync.Semaphore(3) // 3 at a time
                        val withIp = all.map { (r, c) -> async { gate.withPermit { Triple(r, c, entryIp(c)) } } }.awaitAll()
                            .filter { it.third != null }.distinctBy { it.third + "|" + it.second.key }
                        val byIp = withIp.map { it.third!! }.distinct()
                            .map { ip -> async { gate.withPermit { ip to app.xo.dns.Tests.dnsRtt(ip, tcp) } } }.awaitAll().toMap()
                        withIp.filter { (byIp[it.third] ?: -1) >= 0 }.sortedBy { byIp[it.third] }
                            .map { Triple(it, it.third!!, byIp[it.third]!!) }
                    }
                }
                var pick: Triple<Triple<Ribbon, Cfg, String?>, String, Int>? = null
                for (c in cands.take(8)) {
                    val err = app.xo.dns.Tests.entryWorks(c.second, c.first.second.key, tcp)
                    if (err == null) { pick = c; break } else why = "${c.second}: $err"
                }
                val p = pick ?: run {
                    toast(if (cands.isEmpty()) "هیچ ورودی‌ای به DNS جواب نداد" else "${minOf(cands.size, 8)} ورودی امتحان شد و هیچ‌کدام وصل نشد. آخرین خطا — $why" + entryHint(why))
                    dnsBusy = false; return@launch
                }
                val (r, c, _) = p.first
                store.select(c.id)
                toast("خودکار: «${c.name}» · ${p.third}ms")
                if (wg.status.value.upId.isNotEmpty()) wg.down()
                withVpn {
                    Xray.stop(this@MainActivity)
                    DnsVpnService.start(this@MainActivity, p.second, c.key, "${r.name} · ${c.name}", r.hours, tcp)
                    dnsBusy = false
                }
            }
        }

        override fun stopDns() = safe { DnsVpnService.stop(this@MainActivity) }

        override fun startWg(t: app.xo.data.WgTun) = safe {
            Crash.mark(this@MainActivity, "WireGuard connect")
            withVpn {
                DnsVpnService.stop(this@MainActivity)
                Xray.stop(this@MainActivity)
                launch { wg.up(t) }
            }
        }

        override fun stopWg() { launch { wg.down() } }

        override fun startVpn() {
            val id = store.state.value.vpnSelected
            if (store.cfg(id) != null) { connectVpn(id); return }
            // nothing selected: the fastest measured config, else the first usable one
            val c = autoPick(vpn = true) ?: run {
                toast(if (store.state.value.ribbons.any { it.configs.isNotEmpty() }) "هیچ کانفیگی در VPN قابل استفاده نیست" else "هنوز ساب یا کانفیگی اضافه نکرده‌اید"); return
            }
            store.selectVpn(c.id)
            toast("انتخاب خودکار: «${c.name}»")
            connectVpn(c.id)
        }

        override fun switchVpn(cfgId: String) = connectVpn(cfgId)

        /** Starts Xray on [cfgId]; DNS and WireGuard go off first (one tunnel at a time). */
        private fun connectVpn(cfgId: String) = safe {
            Crash.mark(this@MainActivity, "VPN connect")
            // 0.4.5: the config is gone (deleted, or the sub changed): pick one instead of asking
            val (r, c) = store.cfg(cfgId) ?: autoPick(vpn = true)?.let { p ->
                store.selectVpn(p.id); toast("انتخاب خودکار: «${p.name}»"); store.cfg(p.id)
            } ?: run { toast("هنوز ساب یا کانفیگی اضافه نکرده‌اید"); return@safe }
            val out = try {
                XrayConfig.outbound(c.raw).toString()
            } catch (e: Exception) {
                toast(e.message ?: "این کانفیگ در VPN کار نمی‌کند"); return@safe
            }
            vpnBusy = true
            launch {
                if (wg.status.value.upId.isNotEmpty()) wg.down()
                if (DnsVpnService.status.value.on || DnsVpnService.status.value.starting) DnsVpnService.stop(this@MainActivity)
                withVpn {
                    Xray.start(this@MainActivity, c.id, "${r.name} · ${c.name}", c.host, out, iranDirect)
                    vpnBusy = false
                }
            }
        }

        override fun stopVpn() = safe {
            vpnBusy = false
            Xray.stop(this@MainActivity)
        }

        override fun changeIranDirect(on: Boolean) {
            iranDirect = on
            Saved.prefs(this@MainActivity).edit().putBoolean("iran_direct", on).apply()
            val xs = Xray.status.value
            if (xs.on || xs.starting) {
                // reconnect with the new routing, on the config that is connected now
                connectVpn(if (store.cfg(xs.cfgId) != null) xs.cfgId else store.state.value.vpnSelected)
                toast(if (on) "سایت‌های ایرانی مستقیم؛ VPN دوباره وصل می‌شود" else "همه چیز از VPN؛ VPN دوباره وصل می‌شود")
            }
        }

        override fun changeSortByPing(on: Boolean) {
            sortByPing = on
            Saved.prefs(this@MainActivity).edit().putBoolean("sort_by_ping", on).apply()
        }

        private var toldOtherVpn = false

        override suspend fun beforePing() {
            withContext(Dispatchers.IO) { Under.refresh(this@MainActivity) }
            val ours = Xray.status.value.on || DnsVpnService.status.value.on || wg.status.value.upId.isNotEmpty()
            if (!ours && Under.stuckInside() && !toldOtherVpn) {
                toldOtherVpn = true
                toast("VPN برنامه‌ی دیگری روشن است و اجازه نمی‌دهد پینگ‌ها از بیرونش گرفته شود؛ در آن برنامه X1 را مستثنا کنید (v2rayNG: تنظیمات ← Per-app proxy ← حالت Bypass ← X1)")
            }
        }

        override fun changeUsageChart(on: Boolean) {
            usageChart = on
            Saved.prefs(this@MainActivity).edit().putBoolean("usage_chart", on).apply()
        }

        override fun changeAutoPing(min: Int) {
            autoPingMin = min
            Saved.prefs(this@MainActivity).edit().putInt("auto_ping_min", min).apply()
        }

        override fun changeAutoAnyIp(on: Boolean) {
            autoAnyIp = on
            Saved.prefs(this@MainActivity).edit().putBoolean("auto_any_ip", on).apply()
        }

        override fun rememberExit(cfgId: String, ip: String) {
            if (cfgId.isEmpty() || ip.isEmpty() || exitIps[cfgId] == ip) return
            exitIps[cfgId] = ip
            // only configs that still exist are kept
            val ids = store.state.value.ribbons.flatMap { r -> r.configs.map { it.id } }.toSet()
            exitIps.keys.retainAll(ids)
            Saved.prefs(this@MainActivity).edit().putString("exit_ips", org.json.JSONObject(exitIps as Map<*, *>).toString()).apply()
        }

        override fun changeSplit(s: Split) {
            store.setSplit(s)
            val xs = Xray.status.value
            val wgUp = wg.status.value.upId
            when {
                xs.on || xs.starting -> {
                    connectVpn(if (store.cfg(xs.cfgId) != null) xs.cfgId else store.state.value.vpnSelected)
                    toast("تونل جداگانه ذخیره شد؛ VPN دوباره وصل می‌شود")
                }
                wgUp.isNotEmpty() -> {
                    store.state.value.tunnels.firstOrNull { it.id == wgUp }?.let { t -> launch { wg.up(t) } }
                    toast("تونل جداگانه ذخیره شد؛ وایرگارد دوباره وصل می‌شود")
                }
                else -> toast("تونل جداگانه ذخیره شد")
            }
        }

        override fun appList(): List<Pair<String, String>> = try {
            val pm = packageManager
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
                .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                .filter { it.first != packageName }.distinctBy { it.first }.sortedBy { it.second.lowercase() }
        } catch (_: Exception) { emptyList() }

        override fun changeOverrides(alwaysVpn: String, alwaysDirect: String) {
            store.setOverrides(alwaysVpn, alwaysDirect)
            val xs = Xray.status.value
            if (xs.on || xs.starting) {
                connectVpn(if (store.cfg(xs.cfgId) != null) xs.cfgId else store.state.value.vpnSelected)
                toast("استثناها ذخیره شد؛ VPN دوباره وصل می‌شود")
            } else toast("استثناها ذخیره شد")
        }

        override fun changeLearnIr(on: Boolean) {
            store.setLearnIr(on)
            val xs = Xray.status.value
            if (xs.on || xs.starting) {
                connectVpn(if (store.cfg(xs.cfgId) != null) xs.cfgId else store.state.value.vpnSelected)
                toast(if (on) "یادگیری خودکار روشن شد؛ VPN دوباره وصل می‌شود" else "یادگیری خودکار خاموش شد؛ VPN دوباره وصل می‌شود")
            }
        }

        override fun clearLearned() {
            store.clearLearned()
            Xray.dropLearned()
            // answers of this session not read yet must not bring them back on the reconnect
            try { java.io.File(noBackupFilesDir, "xray-dns.log").takeIf { it.exists() }?.let { f -> java.io.RandomAccessFile(f, "rw").use { it.setLength(0) } } } catch (_: Throwable) {}
            val xs = Xray.status.value
            if (xs.on || xs.starting) {
                connectVpn(if (store.cfg(xs.cfgId) != null) xs.cfgId else store.state.value.vpnSelected)
                toast("سایت‌های یادگرفته پاک شد؛ VPN دوباره وصل می‌شود")
            } else toast("سایت‌های یادگرفته پاک شد")
        }
    }
}

/** Port 80 of the entry is blocked: that is the user's network, not the app (known for some entries in Iran). */
private fun entryHint(why: String) =
    if (why.contains("پورت ۸۰")) "\nورودی روی شبکه شما در دسترس نیست؛ ورودی دیگری از سرور ایران امتحان کنید" else ""

@Composable
private fun Root(vm: Vm, crash: String?, onExit: () -> Unit) {
    var crashText by rememberSaveable { mutableStateOf(crash) }
    var menu by remember { mutableStateOf(false) }
    val snack = remember { SnackbarHostState() }
    vm.bindSnack(snack)
    val scroll = rememberScrollState()
    // once the big power button has scrolled away, a small one follows at the bottom
    val farDown = with(androidx.compose.ui.platform.LocalDensity.current) { scroll.value > 300.dp.toPx() }
    Box(Modifier.fillMaxSize().background(Xo.Bg).safeDrawingPadding()) {
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 0.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                // the X1 mark (X and a 1 drawn as an arrow), same as the launcher icon
                androidx.compose.foundation.Image(
                    androidx.compose.ui.res.painterResource(app.xo.R.drawable.ic_launcher_fg), "X1",
                    Modifier.size(64.dp).padding(0.dp)
                )
                Spacer(Modifier.width(0.dp))
                Row(Modifier.weight(1f).padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("XRay One", color = Xo.Dim, fontSize = 12.sp, letterSpacing = 2.sp)
                    Spacer(Modifier.width(8.dp))
                    // app version, small and quiet, always left-to-right
                    Text(
                        "v" + BuildConfig.VERSION_NAME, color = Xo.Dim, fontSize = 10.sp,
                        style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr),
                        modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, Xo.Line, RoundedCornerShape(50))
                            .padding(horizontal = 7.dp, vertical = 1.dp)
                    )
                }
                Icon(
                    Icons.Filled.Settings, "تنظیمات", tint = Xo.Soft,
                    modifier = Modifier.clip(CircleShape).clickable { vm.settingsOpen = true }.padding(8.dp)
                )
                Box {
                    Icon(Icons.Filled.MoreVert, "منو", tint = Xo.Soft, modifier = Modifier.clip(CircleShape).clickable { menu = true }.padding(8.dp))
                    DropdownMenu(menu, { menu = false }, containerColor = Xo.Card2) {
                        DropdownMenuItem({ Text("خاموش کردن همه و خروج") }, { menu = false; onExit() })
                    }
                }
            }
            val dns by DnsVpnService.status.collectAsState()
            val xs by Xray.status.collectAsState()
            val ws by vm.wg.status.collectAsState()
            XoTabBar(vm.tab, listOf(dns.on, xs.on, ws.upId.isNotEmpty())) { vm.tab = it }
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(top = 18.dp, bottom = 110.dp)) {
                Crossfade(vm.tab, label = "tab") { t ->
                    app.xo.ui.TabAccent(t) { when (t) { 0 -> DnsScreen(vm); 1 -> VpnScreen(vm); else -> WgScreen(vm) } }
                }
            }
        }
        androidx.compose.animation.AnimatedVisibility(
            vm.tab != 2 && farDown, Modifier.align(Alignment.BottomCenter).padding(horizontal = 14.dp, vertical = 12.dp),
            enter = androidx.compose.animation.slideInVertically { it } + androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.slideOutVertically { it } + androidx.compose.animation.fadeOut(),
        ) { app.xo.ui.TabAccent(vm.tab) { if (vm.tab == 1) app.xo.ui.MiniPowerVpn(vm) else app.xo.ui.MiniPower(vm) } }
        if (vm.settingsOpen) app.xo.ui.TabAccent(vm.tab) { app.xo.ui.SettingsSheet(vm) { vm.settingsOpen = false } }
        crashText?.let { t -> app.xo.ui.CrashDialog(t) { crashText = null } }
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).padding(16.dp)) {
            Snackbar(it, containerColor = Xo.Card2, contentColor = Xo.Ink, shape = RoundedCornerShape(16.dp))
        }
    }
}
