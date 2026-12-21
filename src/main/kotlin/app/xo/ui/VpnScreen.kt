package app.xo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.xo.data.Geo
import app.xo.data.Pinger
import app.xo.win.XrayWin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The full VPN on Xray: same subscriptions as the DNS tab, one config at a time. */
@Composable
fun VpnScreen(vm: Vm) {
    val st by vm.store.state.collectAsState()
    val xs by XrayWin.status.collectAsState()
    var addRibbon by remember { mutableStateOf(false) }
    val sel = vm.store.cfg(st.vpnSelected)
    val on = xs.on

    Column {
        PowerCard(
            on = on, busy = xs.starting || vm.vpnBusy,
            title = when {
                on || xs.starting -> xs.cfgName
                sel != null -> sel.second.name
                else -> "یک کانفیگ انتخاب کنید"
            },
            sub = when {
                on -> "همه‌ی ترافیک از ${xs.server}" + (if (xs.iranDirect) "  ·  سایت‌های ایرانی مستقیم" else "") + (if (xs.killSwitch) "  ·  کیل‌سوییچ" else "")
                xs.blocked -> "اینترنت با کیل‌سوییچ بسته است"
                sel != null -> "${sel.first.name}  ·  ${sel.second.kind}  ·  ${sel.second.host}"
                else -> "از ساب‌های پایین روی یک کانفیگ بزنید"
            },
            extra = { if (on) LiveLine(vm, ms = vm.vpnMs, place = vm.vpnPlace) },
            onToggle = { if (on || xs.starting) vm.stopVpn() else vm.startVpn() },
        )
        LaunchedEffect(on, xs.cfgId, xs.socksPort) { vm.vpnMs = Vm.TESTING; vm.vpnPlace = null }
        if (on) LiveLoop(xs.cfgId, xs.socksPort, vm.liveTick, everyMs = 60_000) {
            vm.vpnMs = Vm.TESTING
            // through Xray's own SOCKS port
            vm.vpnMs = withContext(Dispatchers.IO) { XrayWin.measure() }
            if (vm.vpnPlace == null && xs.socksPort > 0) vm.vpnPlace = Geo.viaSocks(xs.socksPort)
            // 0.2.0: the auto-ping keeps to configs with this exit IP
            vm.vpnPlace?.let { vm.rememberExit(xs.cfgId, it.ip) }
        }
        if (xs.note.isNotEmpty()) {
            Gap(10)
            Text(xs.note, color = Xo.Bad, fontSize = 13.sp, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
        }
        if (xs.blocked) {
            Gap(8)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
                SmallBtn("دوباره وصل شو") { vm.startVpn() }
                androidx.compose.foundation.layout.Spacer(Modifier.padding(horizontal = 4.dp))
                SmallBtn("خاموش کن و اینترنت را باز کن", color = Xo.Bad) { vm.stopVpn() }
            }
        }

        Gap(14)
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(50)).background(Xo.Card)
                .border(1.dp, if (vm.iranDirect) LocalAccent.current.color.copy(alpha = 0.5f) else Xo.Line, RoundedCornerShape(50))
                .padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "سایت‌های ایرانی بدون VPN", color = Xo.Soft, fontSize = 13.sp,
                modifier = Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable { vm.settingsOpen = true }.padding(vertical = 8.dp)
            )
            Switch(vm.iranDirect, { vm.changeIranDirect(it) }, colors = switchColors(), modifier = Modifier.padding(vertical = 2.dp))
        }

        SectionTitle("ساب‌ها و کانفیگ‌ها") { RoundIcon(Icons.Filled.Add, "ریبون تازه", { addRibbon = true }) }
        if (st.ribbons.isEmpty()) {
            Empty("هنوز سابی نیست", "با + یک ساب اضافه کنید. ساب‌ها بین تب DNS و VPN مشترک‌اند.")
        }
        st.ribbons.forEach { r ->
            RibbonCard(vm, r, st.vpnSelected, onSelect = { vm.pickVpn(it) }, vpn = true)
            Gap(10)
        }
        Gap(6)
        Text(
            "VPN همه‌ی ترافیک کامپیوتر را با موتور Xray (آداپتور Wintun) از سرور کانفیگ می‌برد. روشن کردنش DNS و وایرگارد را خاموش می‌کند و برعکس.",
            color = Xo.Dim, fontSize = 12.sp
        )
        Gap(10)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center) {
            SmallBtn(if (vm.reportBusy) "در حال ساختن گزارش…" else "گزارش / لاگ") { vm.report() }
        }
        Gap(4)
        Text(
            "گزارش (لاگ Xray، کانفیگ بدون رمزها، وضعیت شبکه‌ی ویندوز و تست نشت) کپی و در پوشه‌ی X1 ذخیره می‌شود تا بفرستید.",
            color = Xo.Dim, fontSize = 11.sp, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center
        )
    }

    if (addRibbon) AddRibbonDialog(vm) { addRibbon = false }
}

/** The VPN tab's small power bar, following the scroll. */
@Composable
fun MiniPowerVpn(vm: Vm) {
    val st by vm.store.state.collectAsState()
    val xs by XrayWin.status.collectAsState()
    val sel = vm.store.cfg(st.vpnSelected)
    MiniBar(
        title = when { xs.on -> xs.cfgName; sel != null -> sel.second.name; else -> "کانفیگی انتخاب نشده" },
        on = xs.on, busy = xs.starting || vm.vpnBusy,
        ms = if (xs.on) vm.vpnMs else sel?.let { vm.pings[it.second.id] },
        onPing = {
            if (xs.on) vm.liveTick++ else sel?.let { s ->
                vm.pingOne(s.second, vpn = true)
            }
        },
        onToggle = { if (xs.on) vm.stopVpn() else vm.startVpn() },
    )
}
