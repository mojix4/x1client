package app.xo.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.defaultScrollbarStyle
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.xo.win.DnsMode
import app.xo.win.Elevation
import app.xo.win.Paths
import app.xo.win.Version
import app.xo.win.XrayWin

/** The whole window: top bar, tab bar, the tab, the small power bar, settings, crash report, snackbar. */
@Composable
fun Root(vm: Vm, crash: String?, onExit: () -> Unit) {
    var crashText by remember { mutableStateOf(crash) }
    var menu by remember { mutableStateOf(false) }
    val snack = remember { SnackbarHostState() }
    vm.bindSnack(snack)
    val scroll = rememberScrollState()
    // once the big power button has scrolled away, a small one follows at the bottom
    val farDown = with(LocalDensity.current) { scroll.value > 300.dp.toPx() }
    Box(Modifier.fillMaxSize().background(Xo.Bg)) {
        Column(Modifier.widthIn(max = 620.dp).fillMaxSize().align(Alignment.TopCenter).padding(horizontal = 18.dp)) {
            Row(Modifier.fillMaxWidth().padding(top = 0.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                // the X1 mark (X and a 1 drawn as an arrow), same as the app icon
                Image(rememberVectorPainter(X1Icon.Mark), "X1", Modifier.size(64.dp))
                Row(Modifier.weight(1f).padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("XRay One", color = Xo.Dim, fontSize = 12.sp, letterSpacing = 2.sp)
                    Spacer(Modifier.width(8.dp))
                    // app version, small and quiet, always left-to-right
                    Text(
                        "v" + Version.NAME, color = Xo.Dim, fontSize = 10.sp,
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
            if (!vm.admin) AdminCard()
            val dns by DnsMode.status.collectAsState()
            val xs by XrayWin.status.collectAsState()
            val ws by vm.wg.status.collectAsState()
            XoTabBar(vm.tab, listOf(dns.on, xs.on, ws.upId.isNotEmpty())) { vm.tab = it }
            Box(Modifier.fillMaxSize()) {
                Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(top = 18.dp, bottom = 110.dp)) {
                    Crossfade(vm.tab, label = "tab") { t ->
                        TabAccent(t) { when (t) { 0 -> DnsScreen(vm); 1 -> VpnScreen(vm); else -> WgScreen(vm) } }
                    }
                }
                VerticalScrollbar(
                    rememberScrollbarAdapter(scroll),
                    // in the side gutter, clear of the cards
                    Modifier.align(Alignment.CenterEnd).offset(x = 12.dp).fillMaxHeight().padding(vertical = 18.dp),
                    style = defaultScrollbarStyle().copy(unhoverColor = Xo.Line, hoverColor = Xo.Dim, thickness = 6.dp)
                )
            }
        }
        AnimatedVisibility(
            vm.tab != 2 && farDown, Modifier.align(Alignment.BottomCenter).widthIn(max = 620.dp).padding(horizontal = 14.dp, vertical = 12.dp),
            enter = slideInVertically { it } + fadeIn(), exit = slideOutVertically { it } + fadeOut(),
        ) { TabAccent(vm.tab) { if (vm.tab == 1) MiniPowerVpn(vm) else MiniPower(vm) } }
        if (vm.settingsOpen) TabAccent(vm.tab) { SettingsSheet(vm) { vm.settingsOpen = false } }
        crashText?.let { t -> CrashDialog(t) { crashText = null } }
        SnackbarHost(snack, Modifier.align(Alignment.BottomCenter).widthIn(max = 620.dp).padding(16.dp)) {
            Snackbar(it, containerColor = Xo.Card2, contentColor = Xo.Ink, shape = RoundedCornerShape(16.dp))
        }
    }
}

/** X1 runs without admin rights (the user said no to UAC): nothing can be turned on. */
@Composable
private fun AdminCard() {
    Gap(4)
    XoCard(accent = Xo.Bad.copy(alpha = 0.6f)) {
        Column(Modifier.padding(16.dp)) {
            Text("بدون دسترسی Administrator", color = Xo.Bad, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Gap(4)
            Text(
                "برای عوض کردن DNS ویندوز، ساختن آداپتور VPN و روشن کردن وایرگارد، X1 باید با دسترسی ادمین اجرا شود. ساب‌ها و پینگ بدون آن هم کار می‌کنند.",
                color = Xo.Soft, fontSize = 12.sp
            )
            Gap(8)
            if (Paths.isWindows) SmallBtn("اجرای دوباره با دسترسی ادمین", Xo.Gold) {
                if (Elevation.relaunchElevated(listOf("--elevated"))) kotlin.system.exitProcess(0)
            }
        }
    }
    Gap(10)
}
