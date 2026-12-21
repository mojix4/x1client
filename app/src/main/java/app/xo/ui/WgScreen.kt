package app.xo.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.xo.data.WgTun
import app.xo.wg.Wg
import kotlinx.coroutines.delay

@Composable
fun WgScreen(vm: Vm) {
    val st by vm.store.state.collectAsState()
    val ws by vm.wg.status.collectAsState()
    val ctx = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var paste by remember { mutableStateOf(false) }
    var fromSub by remember { mutableStateOf(false) }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        try {
            val text = ctx.contentResolver.openInputStream(uri)!!.bufferedReader().readText()
            val name = (uri.lastPathSegment ?: "").substringAfterLast('/').substringBeforeLast(".conf")
            vm.addWg(name, text)
        } catch (e: Exception) {
            vm.toast("فایل خوانده نشد")
        }
    }

    LiveLoop(ws.upId, everyMs = 2000) { if (ws.upId.isNotEmpty()) vm.wg.poll() }
    LaunchedEffect(ws.upId) { vm.liveMs = Vm.TESTING; vm.place = null }
    if (ws.upId.isNotEmpty()) LiveLoop(ws.upId, vm.liveTick, everyMs = 60_000) {
        if (vm.liveMs == Vm.TESTING) delay(1500) // let the first handshake finish
        vm.liveMs = Vm.TESTING
        // through the tunnel: 1.1.1.1 answers from wherever the server is
        vm.liveMs = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { app.xo.data.Pinger.tcp("1.1.1.1", 443) }
        if (vm.place == null) vm.place = app.xo.data.Geo.lookup()
    }

    Column {
        SectionTitle("تونل‌های وایرگارد") {
            Box {
                RoundIcon(Icons.Filled.Add, "افزودن", { menu = true })
                DropdownMenu(menu, { menu = false }, containerColor = Xo.Card2) {
                    DropdownMenuItem({ Text("از فایل کانفیگ") }, { menu = false; pick.launch(arrayOf("*/*")) })
                    DropdownMenuItem({ Text("چسباندن متن") }, { menu = false; paste = true })
                    DropdownMenuItem({ Text("از ساب‌هایی که اضافه کرده‌اید") }, { menu = false; fromSub = true })
                }
            }
        }
        if (ws.note.isNotEmpty()) {
            Text(ws.note, color = Xo.Bad, fontSize = 13.sp, modifier = Modifier.padding(bottom = 10.dp))
        }
        if (st.tunnels.isEmpty()) {
            Empty("تونلی نیست", "فایل یا لینک وایرگارد را با + اضافه کنید. اگر سابی که اضافه کرده‌اید کانفیگ وایرگارد داشته باشد، خودش اینجا می‌آید.")
        }
        st.tunnels.forEach { t ->
            TunnelCard(vm, t, up = ws.upId == t.id, busy = ws.busy, rx = ws.rx, tx = ws.tx, hs = ws.handshake)
            Gap(10)
        }
        Gap(6)
        Text("وایرگارد همه‌ی ترافیک را از سرور می‌برد؛ روشن کردن آن، حالت تحریم‌شکن را خاموش می‌کند و برعکس. کانفیگ‌های وایرگاردِ هر ساب خودکار اینجا می‌آیند.", color = Xo.Dim, fontSize = 12.sp)
    }

    if (paste) {
        var name by remember { mutableStateOf("") }
        var text by remember { mutableStateOf("") }
        XoDialog("وایرگارد از متن", { paste = false }, "افزودن", { if (vm.addWg(name, text)) paste = false }) {
            Field(name, { name = it }, "نام (اختیاری)")
            Gap(8)
            Field(text, { text = it }, "متن فایل یا لینک wireguard://", "[Interface]…", lines = 5, ltr = true)
            Gap(4)
            Text("چسباندن از کلیپ‌بورد", color = LocalAccent.current.color, fontSize = 13.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { text = clip(ctx) }.padding(6.dp))
        }
    }
    if (fromSub) {
        val subs = st.ribbons.filter { it.sub.isNotBlank() }
        XoDialog("از کدام ساب؟", { fromSub = false }, "بستن", { fromSub = false }, dismiss = "") {
            if (subs.isEmpty()) Text("هنوز هیچ سابی اضافه نکرده‌اید؛ اول در صفحه‌ی اول با + یک ساب بدهید.", color = Xo.Soft)
            subs.forEach { r ->
                Text(
                    r.name, color = Xo.Ink, fontSize = 15.sp,
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable {
                        fromSub = false
                        vm.launch {
                            try {
                                val n = vm.store.importWg(r.id)
                                vm.toast(if (n == 0) (if (vm.store.wgCount(r.id) > 0) "تونل‌های این ساب به‌روز شدند" else "این ساب کانفیگ وایرگارد ندارد") else "$n تونل اضافه شد")
                            } catch (e: Exception) {
                                vm.toast(e.message ?: "دریافت نشد")
                            }
                        }
                    }.background(Xo.Card2).padding(14.dp)
                )
                Gap(8)
            }
        }
    }
}

@Composable
private fun TunnelCard(vm: Vm, t: WgTun, up: Boolean, busy: Boolean, rx: Long, tx: Long, hs: Long) {
    var menu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var show by remember { mutableStateOf(false) }
    var del by remember { mutableStateOf(false) }
    val ctx = LocalContext.current
    val endpoint = remember(t.conf) { app.xo.data.Links.wgEndpoint(t.conf) }
    // 0.4.9 (issue #1, finding 5): a file that is not a full tunnel, or has no DNS, leaks
    val leak = remember(t.conf) { app.xo.data.WgCheck.check(t.conf).warning() }
    val accent = LocalAccent.current.color
    XoCard(accent = if (up) accent else null) {
        Column(Modifier.padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(if (up) Xo.Live else Xo.Line))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(t.name, color = Xo.Ink, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(endpoint, color = Xo.Soft, fontSize = 12.sp, maxLines = 1)
                }
                // 0.5.2: no ping until connected; then WireGuard's own, through the tunnel
                if (up) { PingChip(vm.liveMs) { vm.pingTunnel(t) }; Spacer(Modifier.width(4.dp)) }
                Switch(up, { on -> if (on) vm.startWg(t) else vm.stopWg() }, enabled = !busy, colors = switchColors())
                Box {
                    Icon(Icons.Filled.MoreVert, "گزینه‌ها", tint = Xo.Soft, modifier = Modifier.clip(CircleShape).clickable { menu = true }.padding(8.dp))
                    DropdownMenu(menu, { menu = false }, containerColor = Xo.Card2) {
                        DropdownMenuItem({ Text("تغییر نام") }, { menu = false; rename = true })
                        DropdownMenuItem({ Text("دیدن فایل") }, { menu = false; show = true })
                        DropdownMenuItem({ Text("حذف", color = Xo.Bad) }, { menu = false; del = true })
                    }
                }
            }
            if (leak != null) {
                Gap(8)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(leak, color = Xo.Bad, fontSize = 12.sp, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    SmallBtn("اصلاح", Xo.Bad) {
                        vm.store.setTunnelConf(t.id, app.xo.data.WgCheck.fix(t.conf))
                        vm.toast(if (up) "اصلاح شد؛ برای اثر، تونل را یک بار خاموش و روشن کنید" else "اصلاح شد: همه‌ی ترافیک و DNS از تونل می‌رود")
                    }
                }
            }
            if (up) {
                LiveLine(vm)
                Gap(10)
                val ago = if (hs > 0) ((System.currentTimeMillis() - hs) / 1000).coerceAtLeast(0) else -1
                Text(
                    "↓ ${bytes(rx)}   ↑ ${bytes(tx)}   ·   " + if (ago < 0) "در انتظار دست‌دادن…" else "آخرین دست‌دادن ${ago} ثانیه پیش",
                    color = if (ago in 0..180) accent else Xo.Soft, fontSize = 12.sp
                )
            }
        }
    }
    if (rename) {
        var name by remember { mutableStateOf(t.name) }
        XoDialog("نام تونل", { rename = false }, "ذخیره", { vm.store.renameTunnel(t.id, name); rename = false }) {
            Field(name, { name = it }, "نام")
        }
    }
    if (show) {
        XoDialog(t.name, { show = false }, "کپی", {
            (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("wg", t.conf)); show = false
        }, dismiss = "بستن") {
            Text(
                t.conf, color = Xo.Ink, fontFamily = FontFamily.Monospace, fontSize = 11.sp,
                style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr),
                modifier = Modifier.clip(RoundedCornerShape(12.dp)).background(Xo.Bg).horizontalScroll(rememberScrollState()).padding(12.dp)
            )
        }
    }
    if (del) XoDialog("حذف «${t.name}»؟", { del = false }, "حذف", {
        if (up) vm.stopWg()
        vm.store.deleteTunnel(t.id); del = false
    }, danger = true) {}
}

/** Validates and adds a tunnel; accepts a .conf text or a wireguard:// link. */
fun Vm.addWg(name: String, text: String): Boolean {
    var conf = text.trim()
    var n = name
    if (conf.startsWith("wireguard://")) {
        val got = app.xo.data.Links.wgConf(conf) ?: run { toast("لینک وایرگارد درست نیست"); return false }
        if (n.isBlank()) n = got.first
        conf = got.second
    }
    val err = Wg.check(conf)
    if (err != null) { toast("فایل وایرگارد درست نیست: $err"); return false }
    store.addTunnel(n, conf)
    val leak = app.xo.data.WgCheck.check(conf).warning()
    toast(if (leak == null) "تونل اضافه شد" else "تونل اضافه شد. $leak (دکمه‌ی «اصلاح» روی کارت تونل)")
    return true
}
