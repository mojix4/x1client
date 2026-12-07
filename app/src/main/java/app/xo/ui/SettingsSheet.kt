package app.xo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Settings, opened from the gear in the top bar. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(vm: Vm, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var core by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { core = withContext(Dispatchers.IO) { app.xo.xray.Xray.version(ctx) } }
    val app = remember {
        try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
    }
    ModalBottomSheet(
        onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Xo.Card, contentColor = Xo.Ink, shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).imePadding()
                .padding(horizontal = 20.dp).padding(bottom = 18.dp).navigationBarsPadding()
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("تنظیمات", fontWeight = FontWeight.Bold, fontSize = 19.sp, color = Xo.Ink, modifier = Modifier.weight(1f))
                // 0.4.5: a clear way back besides the phone's Back (same as Windows 0.1.3)
                androidx.compose.foundation.layout.Box(
                    Modifier.clip(RoundedCornerShape(50)).background(Xo.Card2).border(1.dp, Xo.Line, RoundedCornerShape(50))
                        .clickable(onClick = onClose).padding(horizontal = 14.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) { Text("✕  بستن", color = Xo.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium) }
            }
            Gap(16)
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Xo.Card2)
                    .border(1.dp, if (vm.iranDirect) Xo.Teal.copy(alpha = 0.45f) else Xo.Line, RoundedCornerShape(20.dp))
                    .padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("سایت‌های ایرانی بدون VPN", color = Xo.Ink, fontWeight = FontWeight.Medium, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Switch(vm.iranDirect, { vm.changeIranDirect(it) }, colors = switchColors(Xo.Teal))
                }
                Gap(4)
                Text(
                    if (vm.iranDirect)
                        "روشن: هر چه سرورش در ایران است (بر اساس آی‌پی، geoip:ir) و شبکه‌ی داخلی مستقیم باز می‌شود؛ بقیه از VPN. پسوند .ir ملاک نیست: سایت .ir که پشت Cloudflare یا روی سرور خارج است از VPN می‌رود. بانک‌ها و سایت‌های دولتی که با آی‌پی خارج باز نمی‌شوند هم کار می‌کنند و حجم سرور کمتر مصرف می‌شود."
                    else "خاموش: همه چیز جز شبکه‌ی داخلی (و فهرست «همیشه مستقیم») از VPN می‌رود.",
                    color = Xo.Soft, fontSize = 12.sp
                )
                Gap(4)
                Text("فقط روی تب VPN اثر دارد؛ اگر وصل باشید، VPN با تنظیم تازه دوباره وصل می‌شود.", color = Xo.Dim, fontSize = 11.sp)
            }
            Gap(14)
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Xo.Card2)
                    .border(1.dp, if (vm.sortByPing) Xo.Teal.copy(alpha = 0.45f) else Xo.Line, RoundedCornerShape(20.dp))
                    .padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 14.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("مرتب‌سازی کانفیگ‌ها بر اساس پینگ", color = Xo.Ink, fontWeight = FontWeight.Medium, fontSize = 15.sp, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Switch(vm.sortByPing, { vm.changeSortByPing(it) }, colors = switchColors(Xo.Teal))
                }
                Gap(4)
                Text(
                    if (vm.sortByPing)
                        "روشن: در هر ریبون، کانفیگ‌ها بر اساس آخرین پینگِ همین تب مرتب می‌شوند: کمترین پینگ بالا و کانفیگ‌هایی که جواب نداده‌اند آخر فهرست. مرتب‌سازی وقتی اعمال می‌شود که پینگ‌گرفتن تمام شده باشد، تا فهرست زیر دستتان نپرد."
                    else "خاموش: کانفیگ‌ها با همان ترتیب خود ساب نشان داده می‌شوند.",
                    color = Xo.Soft, fontSize = 12.sp
                )
            }
            Gap(14)
            LearnedSites(vm)
            Gap(14)
            Overrides(vm)
            Gap(18)
            Text(
                "X1 $app" + if (core.isNotEmpty()) "  ·  $core" else "", color = Xo.Dim, fontSize = 11.sp,
                style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/** "همیشه از VPN" / "همیشه مستقیم": one domain or IP/CIDR per line, saved in the Store. */
@Composable
private fun Overrides(vm: Vm) {
    val st by vm.store.state.collectAsState()
    var vpn by remember(st.alwaysVpn) { mutableStateOf(st.alwaysVpn) }
    var direct by remember(st.alwaysDirect) { mutableStateOf(st.alwaysDirect) }
    val changed = vpn.trim() != st.alwaysVpn || direct.trim() != st.alwaysDirect
    val bad = remember(vpn, direct) { app.xo.xray.XrayConfig.parseList(vpn).bad + app.xo.xray.XrayConfig.parseList(direct).bad }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Xo.Card2)
            .border(1.dp, if (changed) Xo.Gold.copy(alpha = 0.5f) else Xo.Line, RoundedCornerShape(20.dp))
            .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 10.dp)
    ) {
        Text("استثناها", color = Xo.Ink, fontWeight = FontWeight.Medium, fontSize = 15.sp)
        Gap(4)
        Text(
            "هر خط یک دامنه (زیردامنه‌هایش هم) یا آی‌پی/CIDR. «همیشه از VPN» بر همه چیز مقدم است؛ مثلاً پنل .ir خودتان که سرورش خارج است.",
            color = Xo.Soft, fontSize = 12.sp
        )
        Gap(10)
        Field(vpn, { vpn = it }, "همیشه از VPN", "panel.example.ir\n203.0.113.0/24", lines = 3, ltr = true)
        Gap(8)
        Field(direct, { direct = it }, "همیشه مستقیم", "example.com\n192.0.2.10", lines = 3, ltr = true)
        if (bad.isNotEmpty()) {
            Gap(6)
            Text(
                "این خط‌ها شناخته نشد و نادیده گرفته می‌شود: " + bad.take(3).joinToString("، ") + if (bad.size > 3) " …" else "",
                color = Xo.Bad, fontSize = 11.sp
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("فقط روی تب VPN اثر دارد.", color = Xo.Dim, fontSize = 11.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.changeOverrides(vpn.trim(), direct.trim()) }, enabled = changed) {
                Text("ذخیره", color = if (changed) Xo.Gold else Xo.Dim, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** 0.4.4: «یادگیری خودکار» and how many Iranian sites were learned, with a button to forget them. */
@Composable
private fun LearnedSites(vm: Vm) {
    val st by vm.store.state.collectAsState()
    var ask by remember { mutableStateOf(false) }
    val n = st.learnedIr.size
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Xo.Card2)
            .border(1.dp, Xo.Line, RoundedCornerShape(20.dp))
            .padding(start = 16.dp, end = 10.dp, top = 12.dp, bottom = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("یادگیری خودکار سایت‌های ایرانی", color = Xo.Ink, fontWeight = FontWeight.Medium, fontSize = 15.sp, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(8.dp))
            Switch(st.learnIr, { vm.changeLearnIr(it) }, colors = switchColors(Xo.Teal))
        }
        Gap(4)
        Text(
            "سایتی که از داخل تونل جوابش آی‌پی ایران است یاد گرفته می‌شود و از اتصال بعدی با DNS ایران باز می‌شود تا مستقیم برود. " +
                "هیچ سایتی برای امتحان به DNS ایران فرستاده نمی‌شود و فهرست «همیشه از VPN» هرگز یاد گرفته نمی‌شود. هر سایت بعد از ۳۰ روز فراموش می‌شود." +
                if (!st.learnIr) " خاموش: چیزی یاد گرفته نمی‌شود و فهرست یادگرفته هم به کار نمی‌رود." else "",
            color = Xo.Soft, fontSize = 12.sp
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("سایت‌های ایرانیِ یادگرفته: $n", color = Xo.Soft, fontSize = 13.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { ask = true }, enabled = n > 0) {
                Text("پاک کردن", color = if (n > 0) Xo.Bad else Xo.Dim, fontWeight = FontWeight.Bold)
            }
        }
    }
    if (ask) XoDialog("پاک کردن سایت‌های یادگرفته؟", { ask = false }, "پاک کردن", { ask = false; vm.clearLearned() }, danger = true) {
        Text("$n سایت فراموش می‌شود و دوباره از داخل تونل یاد گرفته می‌شود.", color = Xo.Soft, fontSize = 13.sp)
    }
}

