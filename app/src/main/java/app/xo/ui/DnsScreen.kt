package app.xo.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.xo.data.Cfg
import app.xo.data.Geo
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import app.xo.data.Names
import app.xo.data.Ribbon
import app.xo.dns.DnsVpnService
import app.xo.dns.PrivateDns
import app.xo.dns.Saved
import app.xo.dns.TestItem
import app.xo.dns.Tests
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun DnsScreen(vm: Vm) {
    val st by vm.store.state.collectAsState()
    val dns by DnsVpnService.status.collectAsState()
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var addRibbon by remember { mutableStateOf(false) }
    var tests by remember { mutableStateOf<List<TestItem>?>(null) }
    var testIp by remember { mutableStateOf("") }
    var testing by remember { mutableStateOf(false) }
    var tcp by remember { mutableStateOf(Saved.prefs(ctx).getBoolean("tcp", false)) }
    var tcpInfo by remember { mutableStateOf(false) }
    var auto by remember { mutableStateOf(Saved.prefs(ctx).getBoolean("auto", false)) }
    var autoInfo by remember { mutableStateOf(false) }
    val sel = vm.store.cfg(st.selected)

    Column {
        PowerCard(
            on = dns.on, busy = dns.starting || vm.dnsBusy,
            title = when {
                dns.on -> dns.cfgName
                auto -> "خودکار"
                sel != null -> sel.second.name
                else -> "یک کانفیگ انتخاب کنید"
            },
            sub = when {
                dns.on -> "ورودی ${dns.entry}" + (if (dns.until > 0) "  ·  فعال تا ${hm(dns.until)}" else "")
                auto -> "سریع‌ترین ورودی‌ای که جواب بدهد"
                sel != null -> "${sel.first.name}  ·  ${sel.second.host}"
                else -> "از ساب‌های پایین روی یک کانفیگ بزنید"
            },
            extra = { if (dns.on) LiveLine(vm) },
            onToggle = { if (dns.on || dns.starting) vm.stopDns() else vm.startDns(tcp, auto) },
        )
        LaunchedEffect(dns.on, dns.entry, dns.tcp) {
            vm.liveMs = Vm.TESTING; vm.place = null
            if (dns.on && dns.entry.isNotEmpty()) vm.place = Geo.lookup(dns.entry)
        }
        if (dns.on && dns.entry.isNotEmpty()) LiveLoop(dns.entry, dns.tcp, vm.liveTick, everyMs = 60_000) {
            vm.liveMs = Vm.TESTING
            vm.liveMs = withContext(Dispatchers.IO) { Tests.dnsRtt(dns.entry, dns.tcp) }
        }
        if (dns.on) {
            Gap(8)
            Text(
                "${dns.queries} پرسش" + (if (dns.failed > 0) "  ·  ${dns.failed} بی‌جواب" else "") + (if (dns.tcp) "  ·  از راه TCP" else ""),
                color = Xo.Dim, fontSize = 12.sp, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center
            )
        }
        if (dns.note.isNotEmpty()) {
            Gap(10)
            Text(dns.note, color = Xo.Bad, fontSize = 13.sp, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
        }

        Gap(14)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Pill("تست اتصال", Modifier.weight(1f), busy = testing) {
                // 0.4.5: nothing selected: the fastest measured config, else the first one
                val s = vm.store.cfg(vm.store.state.value.selected)
                    ?: vm.autoPick(vpn = false)?.let { c -> vm.select(c); vm.toast("انتخاب خودکار: «${c.name}»"); vm.store.cfg(c.id) }
                if (s == null) { vm.toast("هنوز ساب یا کانفیگی اضافه نکرده‌اید"); return@Pill }
                testing = true
                scope.launch {
                    // test from the phone's own network, not through a WireGuard tunnel
                    if (vm.wg.status.value.upId.isNotEmpty()) { vm.wg.down(); vm.toast("وایرگارد برای تست خاموش شد") }
                    val ip = vm.entryIp(s.second)
                    testIp = ip ?: ""
                    tests = if (ip == null) listOf(TestItem("پیدا کردن آدرس", false, "آدرس ${s.second.host} پیدا نشد")) else Tests.run(ctx, ip, s.second.key)
                    testing = false
                }
            }
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(50)).background(Xo.Card).border(1.dp, Xo.Line, RoundedCornerShape(50))
                    .padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically
            ) {
                Text("حالت TCP  ⓘ", color = Xo.Soft, fontSize = 13.sp, modifier = Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable { tcpInfo = true }.padding(vertical = 8.dp))
                Switch(tcp, {
                    tcp = it; Saved.prefs(ctx).edit().putBoolean("tcp", it).apply()
                    if (dns.on) vm.startDns(it, auto)
                }, colors = switchColors(), modifier = Modifier.padding(vertical = 2.dp))
            }
        }

        Gap(10)
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(50)).background(Xo.Card).border(1.dp, if (auto) LocalAccent.current.color.copy(alpha = 0.5f) else Xo.Line, RoundedCornerShape(50))
                .padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            Text("انتخاب خودکار ورودی  ⓘ", color = Xo.Soft, fontSize = 13.sp, modifier = Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable { autoInfo = true }.padding(vertical = 8.dp))
            Switch(auto, {
                auto = it; Saved.prefs(ctx).edit().putBoolean("auto", it).apply()
            }, colors = switchColors(), modifier = Modifier.padding(vertical = 2.dp))
        }

        if (PrivateDns.blocks(ctx) && !PrivateDns.canWrite(ctx)) PrivateDnsCard(ctx)

        SectionTitle("ساب‌ها و کانفیگ‌ها") { RoundIcon(Icons.Filled.Add, "ریبون تازه", { addRibbon = true }) }
        if (st.ribbons.isEmpty()) {
            Empty("هنوز ریبونی نیست", "با + یک ساب XRay One اضافه کنید، یا یک ریبون خالی بسازید و کانفیگ‌ها را دستی بریزید.")
        }
        st.ribbons.forEach { r ->
            RibbonCard(vm, r, st.selected, onSelect = { vm.pickDns(it, tcp) })
            Gap(10)
        }
    }

    if (addRibbon) AddRibbonDialog(vm) { addRibbon = false }
    if (tcpInfo) XoDialog("حالت TCP چیست؟", { tcpInfo = false }, "فهمیدم", { tcpInfo = false }, dismiss = "") {
        Text(
            "پرسش‌های DNS معمولاً از راه UDP و پورت ۵۳ می‌روند. بعضی اپراتورها این پورت را می‌بندند یا جواب را با جواب خودشان عوض می‌کنند. " +
                "حالت TCP همان پرسش‌ها را از راه TCP به ورودی می‌فرستد که دستکاری‌اش سخت‌تر است.\n\n" +
                "خاموش هم باشد، X1 اگر چند بار پشت سر هم از UDP جوابی نگیرد خودش به TCP می‌رود. روشنش کنید وقتی سایت‌ها گاهی باز می‌شوند و گاهی نه، یا تست «DNS ورودی» خطا می‌دهد. TCP کمی کندتر است.",
            color = Xo.Soft, fontSize = 14.sp
        )
    }
    if (autoInfo) XoDialog("انتخاب خودکار", { autoInfo = false }, "فهمیدم", { autoInfo = false }, dismiss = "") {
        Text(
            "روشن باشد، با زدن دکمه X1 همه‌ی ورودی‌های همه‌ی ساب‌ها را پینگ DNS می‌گیرد و از سریع‌ترین شروع می‌کند؛ اولین ورودی‌ای که فعال شود و درست جواب بدهد وصل می‌شود. " +
                "دیگر لازم نیست کانفیگی انتخاب کنید.",
            color = Xo.Soft, fontSize = 14.sp
        )
    }
    tests?.let { TestsDialog(it, testIp, ctx) { tests = null } }
}

private fun hm(t: Long) = SimpleDateFormat("HH:mm", Locale.US).format(Date(t))

@Composable
fun switchColors(accent: androidx.compose.ui.graphics.Color = LocalAccent.current.color) = SwitchDefaults.colors(
    checkedThumbColor = Xo.Bg, checkedTrackColor = accent, uncheckedThumbColor = Xo.Soft,
    uncheckedTrackColor = Xo.Card2, uncheckedBorderColor = Xo.Line,
)

@Composable
fun PowerCard(on: Boolean, busy: Boolean, title: String, sub: String, extra: @Composable () -> Unit = {}, accent: androidx.compose.ui.graphics.Color = LocalAccent.current.color, onToggle: () -> Unit) {
    // the tab's own colour carries the "on" look; a small green dot and «وصل» keep the live state recognisable
    val deep = LocalAccent.current.deep
    val ring by animateColorAsState(if (on) accent else Xo.Line, tween(500), label = "ring")
    val pulse = rememberInfiniteTransition(label = "p").animateFloat(0.25f, 0.6f, infiniteRepeatable(tween(1400), RepeatMode.Reverse), label = "a")
    XoCard(accent = if (on) accent.copy(alpha = 0.7f) else null) {
        Column(Modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(150.dp)
                    .drawBehind {
                        if (on || busy) drawCircle(
                            Brush.radialGradient(listOf(accent.copy(alpha = if (busy) pulse.value * 0.5f else pulse.value * 0.55f), accent.copy(alpha = 0f))),
                            radius = size.minDimension / 2f
                        )
                        drawCircle(ring, radius = size.minDimension / 2.6f, style = Stroke(width = 2.dp.toPx()))
                    }
                    .clip(CircleShape)
                    .clickable(onClick = onToggle),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    Modifier.size(96.dp).clip(CircleShape)
                        .background(if (on) Brush.linearGradient(listOf(accent, deep), Offset.Zero, Offset(300f, 300f)) else Brush.linearGradient(listOf(Xo.Card2, Xo.Card2))),
                    contentAlignment = Alignment.Center
                ) {
                    if (busy) CircularProgressIndicator(color = if (on) Xo.Bg else accent, strokeWidth = 2.dp, modifier = Modifier.size(30.dp))
                    else Text(if (on) "وصل" else "خاموش", color = if (on) Xo.Bg else Xo.Soft, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                }
            }
            Gap(14)
            if (on) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(Xo.Live))
                    Spacer(Modifier.width(6.dp))
                    Text("وصل است", color = Xo.Live, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                }
                Gap(4)
            }
            Text(title, color = Xo.Ink, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Gap(4)
            Text(sub, color = Xo.Soft, fontSize = 12.sp, textAlign = TextAlign.Center, maxLines = 2)
            extra()
        }
    }
}

@Composable
fun Pill(text: String, modifier: Modifier = Modifier, busy: Boolean = false, onClick: () -> Unit) {
    val a = LocalAccent.current
    Box(
        modifier.clip(RoundedCornerShape(50)).background(Xo.Card).border(1.dp, a.deep, RoundedCornerShape(50))
            .clickable(enabled = !busy, onClick = onClick).padding(vertical = 13.dp),
        contentAlignment = Alignment.Center
    ) {
        if (busy) CircularProgressIndicator(color = a.color, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
        else Text(text, color = a.color, fontWeight = FontWeight.Medium, fontSize = 14.sp)
    }
}

@Composable
fun Empty(title: String, body: String) {
    XoCard {
        Column(Modifier.padding(24.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title, color = Xo.Ink, fontWeight = FontWeight.Medium)
            Gap(6)
            Text(body, color = Xo.Soft, fontSize = 13.sp, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun PrivateDnsCard(ctx: Context) {
    Gap(14)
    XoCard {
        Column(Modifier.padding(18.dp)) {
            Text("Private DNS گوشی روشن است", color = Xo.Bad, fontWeight = FontWeight.Bold)
            Gap(6)
            Text(
                "روی «${PrivateDns.host(ctx)}» تنظیم شده و DNS را دور می‌زند. یا از تنظیمات خاموشش کنید، یا یک بار این دستور adb را بزنید تا X1 خودش موقع روشن کردن خاموشش کند و بعد برگرداند:",
                color = Xo.Soft, fontSize = 13.sp
            )
            Gap(8)
            Text(
                PrivateDns.ADB, color = LocalAccent.current.color, fontSize = 11.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Xo.Bg).clickable {
                    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("adb", PrivateDns.ADB))
                }.padding(10.dp),
                style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr)
            )
            Gap(10)
            Pill("باز کردن تنظیمات شبکه") {
                try { ctx.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) } catch (_: Exception) {}
            }
        }
    }
}

/** One subscription (or hand-made list) and its configs; shared by the DNS and VPN tabs. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun RibbonCard(vm: Vm, r: Ribbon, selected: String, onSelect: (Cfg) -> Unit, accent: androidx.compose.ui.graphics.Color = LocalAccent.current.color, vpn: Boolean = false) {
    var open by remember(r.id) { mutableStateOf(r.configs.any { it.id == selected } || r.configs.isEmpty()) }
    var menu by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var addCfg by remember { mutableStateOf(false) }
    var del by remember { mutableStateOf(false) }
    var delCfg by remember { mutableStateOf<Cfg?>(null) }
    // 0.5.0: long press (or right click) on a config: share it (QR, copy) or delete it
    var cfgMenu by remember { mutableStateOf<Cfg?>(null) }
    var share by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    XoCard {
        Column {
            Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(start = 18.dp, end = 6.dp, top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(if (r.configs.any { it.id == selected }) accent else Xo.Line))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(r.name, color = Xo.Ink, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        if (r.sub.isNotBlank()) (Uri.parse(r.sub).host ?: "ساب") + "  ·  ${r.configs.size} کانفیگ" else "دستی  ·  ${r.configs.size} کانفیگ",
                        color = Xo.Soft, fontSize = 12.sp
                    )
                }
                if (!vpn && r.entries.isNotEmpty()) Chip("تحریم‌شکن")
                // 0.4.9 (issue #1, finding 6): the sub's body (every config's credentials) travels in clear
                if (r.sub.startsWith("http://", ignoreCase = true)) Chip("ساب بدون رمزنگاری", Xo.Bad)
                Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null, tint = Xo.Soft)
                Box {
                    Icon(Icons.Filled.MoreVert, "گزینه‌ها", tint = Xo.Soft, modifier = Modifier.clip(CircleShape).clickable { menu = true }.padding(8.dp))
                    DropdownMenu(menu, { menu = false }, containerColor = Xo.Card2) {
                        DropdownMenuItem({ Text("ویرایش (نام و لینک ساب)") }, { menu = false; rename = true })
                        DropdownMenuItem({ Text(if (r.sub.isNotBlank()) "اشتراک‌گذاری ساب" else "اشتراک‌گذاری کانفیگ‌ها") }, { menu = false; share = true })
                        DropdownMenuItem({ Text("پینگ همه") }, { menu = false; open = true; vm.pingRibbon(r.id, vpn) })
                        if (r.sub.isNotBlank()) DropdownMenuItem({ Text("به‌روزرسانی ساب") }, { menu = false; scope.launch { vm.refresh(r.id) } })
                        DropdownMenuItem({ Text("افزودن کانفیگ دستی") }, { menu = false; addCfg = true })
                        DropdownMenuItem({ Text("حذف ریبون", color = Xo.Bad) }, { menu = false; del = true })
                    }
                }
            }
            // 0.5.3: traffic, days left and the last 7 days, when the sub's server sends them
            if (r.usage.known) UsageStrip(r.usage, accent, Modifier.padding(start = 18.dp, end = 18.dp, bottom = 12.dp), chart = vm.usageChart)
            AnimatedVisibility(open) {
                Column(Modifier.padding(start = 10.dp, end = 10.dp, bottom = 10.dp)) {
                    val wgN = vm.store.state.collectAsState().value.tunnels.count { it.ribbon == r.id }
                    if (r.configs.isNotEmpty() || wgN > 0) Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (wgN > 0) Text(
                            "$wgN تونل وایرگارد ←", color = Xo.Violet, fontSize = 12.sp,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { vm.tab = 2 }.padding(6.dp)
                        )
                        Spacer(Modifier.weight(1f))
                        if (r.configs.isNotEmpty()) SmallBtn("پینگ همه", accent) { vm.pingRibbon(r.id, vpn) }
                    }
                    vm.displayConfigs(r, vpn).forEach { c ->
                        val isSel = c.id == selected
                        val isEntry = !vpn && c.host in r.entries
                        val why = if (vpn) remember(c.raw) { app.xo.xray.XrayConfig.problem(c.raw) } else null
                        val usable = why == null
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                .background(if (isSel) accent.copy(alpha = 0.10f) else Xo.Card)
                                .combinedClickable(onClick = {
                                    if (usable) onSelect(c) else vm.toast(why ?: "این کانفیگ در VPN کار نمی‌کند")
                                }, onLongClick = { cfgMenu = c })
                                .padding(horizontal = 12.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier.size(18.dp).clip(CircleShape).border(1.5.dp, if (isSel) accent else Xo.Dim, CircleShape),
                                contentAlignment = Alignment.Center
                            ) { if (isSel) Box(Modifier.size(9.dp).clip(CircleShape).background(accent)) }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(c.name, color = if (usable) Xo.Ink else Xo.Dim, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("${c.kind}  ·  ${c.host}", color = Xo.Dim, fontSize = 11.sp, maxLines = 1)
                            }
                            if (isEntry) Chip("ورودی", accent)
                            if (!usable) Chip("ناسازگار", Xo.Dim)
                            Spacer(Modifier.width(6.dp))
                            PingChip(vm.pings[c.id]) { vm.pingOne(c, vpn) }
                        }
                    }
                    if (r.sub.isBlank()) {
                        Gap(6)
                        Box(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).border(1.dp, Xo.Line, RoundedCornerShape(14.dp))
                                .clickable { addCfg = true }.padding(14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Filled.Add, null, tint = accent, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("کانفیگ دستی", color = accent, fontSize = 14.sp)
                            }
                        }
                    } else if (r.configs.isEmpty()) {
                        Text("ساب هنوز دریافت نشده. از منو «به‌روزرسانی ساب» را بزنید.", color = Xo.Soft, fontSize = 12.sp, modifier = Modifier.padding(10.dp))
                    }
                }
            }
        }
    }

    if (rename) {
        // 0.5.0: the sub link can be changed too (a new link from the panel replaces the old one)
        val ctx = LocalContext.current
        var name by remember { mutableStateOf(r.name) }
        var link by remember { mutableStateOf(r.sub) }
        XoDialog("ویرایش ریبون", { rename = false }, "ذخیره", {
            val l = link.trim()
            if (l.isNotEmpty() && !l.startsWith("http")) { vm.toast("لینک ساب باید با http شروع شود"); return@XoDialog }
            if (vm.store.editRibbon(r.id, name, l)) vm.launch { vm.refresh(r.id) }
            rename = false
        }) {
            Field(name, { name = it }, "نام", "خالی بماند: یک شماره")
            Gap(10)
            Field(link, { link = it }, "لینک ساب", "https://…/sub/…", ltr = true)
            if (link.trim().startsWith("http://", ignoreCase = true)) {
                Gap(6)
                Text("این ساب بدون رمزنگاری (http) است؛ اگر پنل HTTPS دارد، از لینک https استفاده کنید.", color = Xo.Bad, fontSize = 12.sp)
            }
            Gap(4)
            Text("چسباندن از کلیپ‌بورد", color = LocalAccent.current.color, fontSize = 13.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                link = clip(ctx).trim()
            }.padding(6.dp))
            Gap(4)
            Text(
                if (r.sub.isBlank()) "با گذاشتن لینک، این ریبون دستی به ساب تبدیل می‌شود و کانفیگ‌های ساب جای کانفیگ‌های فعلی را می‌گیرند."
                else "با لینک تازه، ساب همان لحظه دریافت می‌شود و کانفیگ‌هایش جای قبلی‌ها را می‌گیرند. خالی کردن لینک، ریبون را دستی می‌کند و کانفیگ‌ها می‌مانند.",
                color = Xo.Dim, fontSize = 12.sp
            )
        }
    }
    if (share) {
        val text = if (r.sub.isNotBlank()) r.sub else r.configs.joinToString("\n") { it.raw }
        if (text.isBlank()) { share = false; vm.toast("این ریبون کانفیگی ندارد") }
        else ShareDialog(vm, r.name, text) { share = false }
    }
    cfgMenu?.let { c ->
        ShareDialog(vm, c.name, c.raw, onDelete = { cfgMenu = null; delCfg = c }) { cfgMenu = null }
    }
    if (addCfg) AddConfigDialog(vm, r.id, vpn) { addCfg = false }
    if (del) XoDialog("حذف «${r.name}»؟", { del = false }, "حذف", { vm.store.deleteRibbon(r.id); del = false }, danger = true) {
        Text("کانفیگ‌های این ریبون هم پاک می‌شوند.", color = Xo.Soft)
    }
    delCfg?.let { c ->
        XoDialog("حذف «${c.name}»؟", { delCfg = null }, "حذف", { vm.store.deleteCfg(r.id, c.id); delCfg = null }, danger = true) {
            Text(if (r.sub.isNotBlank()) "با به‌روزرسانی بعدی ساب دوباره برمی‌گردد." else "این کانفیگ از ریبون پاک می‌شود.", color = Xo.Soft)
        }
    }
}

@Composable
fun AddRibbonDialog(vm: Vm, close: () -> Unit) {
    val ctx = LocalContext.current
    val hint = remember { Names.pick(vm.store.names()) }
    var name by remember { mutableStateOf("") }
    var sub by remember { mutableStateOf("") }
    XoDialog("ریبون تازه", close, "ساختن", {
        val s = sub.trim()
        if (s.isNotEmpty() && !s.startsWith("http")) { vm.toast("لینک ساب باید با http شروع شود"); return@XoDialog }
        val r = vm.store.addRibbon(name.ifBlank { hint }, s)
        close()
        if (s.isNotEmpty()) vm.launch { vm.refresh(r.id) }
    }) {
        Field(name, { name = it }, "نام (اختیاری)", hint)
        Gap(10)
        Field(sub, { sub = it }, "لینک ساب (اختیاری)", "https://…/sub/…", ltr = true)
        if (sub.trim().startsWith("http://", ignoreCase = true)) {
            Gap(6)
            // 0.4.9 (issue #1, finding 6)
            Text("این ساب بدون رمزنگاری (http) است: هر کسی سر راه (اپراتور، وای‌فای، مودم) می‌تواند همه‌ی کانفیگ‌ها و رمزهایش را ببیند. اگر پنل HTTPS دارد، از لینک https استفاده کنید.", color = Xo.Bad, fontSize = 12.sp)
        }
        Gap(6)
        Text("بدون لینک، یک ریبون خالی برای کانفیگ‌های دستی ساخته می‌شود.", color = Xo.Dim, fontSize = 12.sp)
        Gap(4)
        Text("چسباندن از کلیپ‌بورد", color = LocalAccent.current.color, fontSize = 13.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
            sub = clip(ctx).trim()
        }.padding(6.dp))
    }
}

@Composable
private fun AddConfigDialog(vm: Vm, ribbonId: String, vpn: Boolean, close: () -> Unit) {
    val ctx = LocalContext.current
    androidx.compose.runtime.LaunchedEffect(Unit) { app.xo.Crash.mark(ctx, "manual config box") }
    var text by remember { mutableStateOf("") }
    XoDialog("کانفیگ دستی", close, "افزودن", {
        val (n, w) = vm.store.addManual(ribbonId, text)
        when {
            n == 0 && w == 0 -> vm.toast("لینکی شناخته نشد (vless، vmess، trojan، ss، hy2، tuic، wireguard)")
            w == 0 -> { vm.toast("$n کانفیگ اضافه شد"); close() }
            n == 0 -> { vm.toast("$w تونل وایرگارد به تب وایرگارد اضافه شد"); close() }
            else -> { vm.toast("$n کانفیگ اضافه شد و $w تونل وایرگارد به تب وایرگارد رفت"); close() }
        }
    }) {
        Field(text, { text = it }, "لینک‌ها، هر خط یکی", "vless://…", lines = 4, ltr = true)
        Gap(4)
        Text("چسباندن از کلیپ‌بورد", color = LocalAccent.current.color, fontSize = 13.sp, modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
            text = clip(ctx)
        }.padding(6.dp))
        Gap(4)
        Text(
            if (vpn) "کانفیگ‌ها در هر دو تب DNS و VPN دیده می‌شوند." else "آدرس سرور کانفیگ، آدرس DNS می‌شود و با رمز خود کانفیگ فعال می‌شود.",
            color = Xo.Dim, fontSize = 12.sp
        )
    }
}

fun clip(ctx: Context): String =
    (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip?.getItemAt(0)?.coerceToText(ctx)?.toString() ?: ""

@Composable
private fun TestsDialog(items: List<TestItem>, ip: String, ctx: Context, close: () -> Unit) {
    XoDialog("نتیجه‌ی تست", close, "تست مرورگر", {
        // the page itself loads by IP (always opens), then checks from inside the browser whether check.xray-one resolves to the entry
        val url = if (ip.isNotEmpty()) "http://$ip/xo-check" else "http://check.xray-one/"
        try { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (_: Exception) {}
    }, dismiss = "بستن") {
        items.forEach { t ->
            Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
                Box(
                    Modifier.padding(top = 5.dp).size(10.dp).clip(CircleShape)
                        .background(when (t.ok) { true -> Xo.Good; false -> Xo.Bad; null -> Xo.Dim })
                )
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(t.title, color = Xo.Ink, fontWeight = FontWeight.Medium, fontSize = 14.sp)
                    Text(t.detail, color = Xo.Soft, fontSize = 12.sp)
                }
            }
        }
        Gap(8)
        Text(
            "«تست مرورگر» صفحه‌ای از ورودی باز می‌کند که خودش می‌گوید مرورگرتان از DNS ورودی استفاده می‌کند یا نه، و اگر نه، چه چیزی را خاموش کنید (Secure DNS در کروم، DNS over HTTPS در فایرفاکس). این صفحه به پنل نسخه‌ی 0.21.1 به بعد نیاز دارد.",
            color = Xo.Dim, fontSize = 12.sp
        )
    }
}

@Composable
fun SmallBtn(text: String, color: androidx.compose.ui.graphics.Color = LocalAccent.current.color, onClick: () -> Unit) {
    Text(
        text, color = color, fontSize = 12.sp, fontWeight = FontWeight.Medium,
        modifier = Modifier.clip(RoundedCornerShape(50)).border(1.dp, color.copy(alpha = 0.55f), RoundedCornerShape(50))
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 5.dp)
    )
}

/**
 * 0.4.4: a config's ping chip you can tap to test just that one again. Never
 * tested yet ([ms] null): a faint "پینگ" in the same place does the same.
 */
@Composable
fun PingChip(ms: Int?, onTap: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(50)).clickable(enabled = ms != app.xo.ui.Vm.TESTING, onClick = onTap)
            .padding(horizontal = 2.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        if (ms == null) Chip("پینگ", Xo.Dim) else PingBadge(ms)
    }
}

/** Green when fast, gold when slow, red when no answer. */
@Composable
fun PingBadge(ms: Int) {
    when {
        ms == app.xo.ui.Vm.TESTING -> CircularProgressIndicator(color = Xo.Soft, strokeWidth = 1.5.dp, modifier = Modifier.size(14.dp))
        ms < 0 -> Chip("بی‌پاسخ", Xo.Bad)
        else -> Chip("$ms ms", ltr = true, color = if (ms < 300) Xo.Good else if (ms < 800) Xo.Gold else Xo.Bad)
    }
}

/** "پینگ 84ms · 🇩🇪 آلمان · 1.2.3.4" under the power button while connected. */
@Composable
fun LiveLine(vm: Vm, ip: String = "", ms: Int = vm.liveMs, place: Geo.Place? = vm.place) {
    Gap(10)
    Row(verticalAlignment = Alignment.CenterVertically) {
        // tap to ping now
        Box(Modifier.clip(RoundedCornerShape(50)).clickable { vm.liveTick++ }.padding(2.dp)) { PingBadge(ms) }
        place?.let { p ->
            Spacer(Modifier.width(8.dp))
            Chip("${p.flag} ${p.country}", Xo.Ink)
            Spacer(Modifier.width(8.dp))
            Chip(ip.ifEmpty { p.ip }, Xo.Soft, ltr = true)
        }
    }
}


/** The small power bar of the DNS tab, following the scroll. */
@Composable
fun MiniPower(vm: Vm) {
    val st by vm.store.state.collectAsState()
    val dns by DnsVpnService.status.collectAsState()
    val ctx = LocalContext.current
    val sel = vm.store.cfg(st.selected)
    val auto = Saved.prefs(ctx).getBoolean("auto", false)
    val tcp = Saved.prefs(ctx).getBoolean("tcp", false)
    val on = dns.on
    MiniBar(
        title = when { on -> dns.cfgName; auto -> "خودکار"; sel != null -> sel.second.name; else -> "کانفیگی انتخاب نشده" },
        on = on, busy = dns.starting || vm.dnsBusy,
        // ping: live while connected, otherwise the picked config's own ping (tap to test)
        ms = if (on) vm.liveMs else sel?.let { vm.pings[it.second.id] },
        onPing = {
            if (on) vm.liveTick++ else sel?.let { s ->
                vm.pingOne(s.second, vpn = false)
            }
        },
        onToggle = { if (on) vm.stopDns() else vm.startDns(tcp, auto) },
    )
}

/** The small power bar that follows the scroll: the picked config, its ping and on/off. */
@Composable
fun MiniBar(title: String, on: Boolean, busy: Boolean, ms: Int?, onPing: () -> Unit, onToggle: () -> Unit, accent: androidx.compose.ui.graphics.Color = LocalAccent.current.color) {
    val edge by animateColorAsState(if (on) accent else Xo.Line, tween(400), label = "edge")
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(50)).background(Xo.Card2).border(1.5.dp, edge, RoundedCornerShape(50))
            .padding(start = 18.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title, color = Xo.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (on) { Box(Modifier.size(6.dp).clip(CircleShape).background(Xo.Live)); Spacer(Modifier.width(4.dp)) }
                Text(
                    when { on -> "وصل"; busy -> "در حال وصل شدن…"; else -> "خاموش" },
                    color = if (on) Xo.Live else Xo.Dim, fontSize = 11.sp
                )
            }
        }
        Box(Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onPing).padding(horizontal = 8.dp, vertical = 6.dp)) {
            if (ms == null) Chip("تست", Xo.Soft) else PingBadge(ms)
        }
        Spacer(Modifier.width(6.dp))
        Box(
            Modifier.size(44.dp).clip(CircleShape)
                .background(if (on) accent.copy(alpha = 0.18f) else Xo.Card)
                .border(1.5.dp, if (on) accent else accent.copy(alpha = 0.6f), CircleShape)
                .clickable(enabled = !busy, onClick = onToggle),
            contentAlignment = Alignment.Center
        ) {
            if (busy) CircularProgressIndicator(color = accent, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
            else {
                val c = accent
                androidx.compose.foundation.Canvas(Modifier.size(20.dp)) {
                    val w = 2.2.dp.toPx()
                    val st = androidx.compose.ui.graphics.drawscope.Stroke(w, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                    drawArc(c, -60f, 300f, false, topLeft = androidx.compose.ui.geometry.Offset(w, w + 1f),
                        size = androidx.compose.ui.geometry.Size(size.width - 2 * w, size.height - 2 * w), style = st)
                    drawLine(c, androidx.compose.ui.geometry.Offset(size.width / 2, 0f), androidx.compose.ui.geometry.Offset(size.width / 2, size.height * 0.45f), w, androidx.compose.ui.graphics.StrokeCap.Round)
                }
            }
        }
    }
}

/**
 * 0.5.0: a config link or a sub link to pass on: a QR code (when it is short
 * enough to scan), copy, the system share sheet; [onDelete] adds a delete button
 * (the long press on a config used to go straight to delete).
 */
@Composable
fun ShareDialog(vm: Vm, title: String, text: String, onDelete: (() -> Unit)? = null, close: () -> Unit) {
    val ctx = LocalContext.current
    XoDialog(title, close, "کپی", {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("X1", text))
        vm.toast("کپی شد"); close()
    }, dismiss = "بستن") {
        if (text.length <= Qr.MAX) QrImage(text, Modifier.fillMaxWidth())
        else Text("برای QR خیلی بلند است؛ کپی کنید.", color = Xo.Soft, fontSize = 12.sp)
        Gap(8)
        Text(
            text.take(400) + if (text.length > 400) " …" else "", color = Xo.Dim, fontSize = 11.sp, maxLines = 4,
            style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr)
        )
        Gap(10)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (onDelete != null) SmallBtn("حذف", Xo.Bad) { onDelete() }
            Spacer(Modifier.width(8.dp))
            SmallBtn("اشتراک…") {
                try {
                    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), title))
                } catch (_: Exception) {}
            }
        }
    }
}
