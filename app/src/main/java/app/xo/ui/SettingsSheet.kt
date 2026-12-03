package app.xo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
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
    LaunchedEffect(Unit) { core = withContext(Dispatchers.IO) { app.xo.xray.XrayVpnService.version() } }
    val app = remember {
        try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName ?: "" } catch (_: Exception) { "" }
    }
    ModalBottomSheet(
        onDismissRequest = onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Xo.Card, contentColor = Xo.Ink, shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 18.dp).navigationBarsPadding()) {
            Text("تنظیمات", fontWeight = FontWeight.Bold, fontSize = 19.sp, color = Xo.Ink)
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
                        "روشن: سایت‌ها و آی‌پی‌های ایران (.ir، geosite:category-ir، geoip:ir) و شبکه‌ی داخلی مستقیم باز می‌شوند؛ بقیه از VPN. بانک‌ها و سایت‌های دولتی که با آی‌پی خارج باز نمی‌شوند هم کار می‌کنند و حجم سرور کمتر مصرف می‌شود."
                    else "خاموش: همه چیز جز شبکه‌ی داخلی از VPN می‌رود.",
                    color = Xo.Soft, fontSize = 12.sp
                )
                Gap(4)
                Text("فقط روی تب VPN اثر دارد؛ اگر وصل باشید، VPN با تنظیم تازه دوباره وصل می‌شود.", color = Xo.Dim, fontSize = 11.sp)
            }
            Gap(18)
            Text(
                "X1 $app" + if (core.isNotEmpty()) "  ·  $core" else "", color = Xo.Dim, fontSize = 11.sp,
                style = androidx.compose.ui.text.TextStyle(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
