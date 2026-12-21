package app.xo.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import app.xo.data.Cfg
import app.xo.data.Ribbon
import app.xo.data.Store
import app.xo.data.WgTun
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.jetbrains.skia.EncodedImageFormat
import java.io.File

/**
 * Renders the tabs to PNG files without a window (gradle renderPreview), to
 * check the layout, RTL and the Persian font on any machine. Sample data only.
 */
fun main(args: Array<String>) {
    val out = File(args.firstOrNull() ?: "build/preview").also { it.mkdirs() }
    val dir = File(out, "data").also { it.deleteRecursively(); it.mkdirs() }
    System.setProperty("x1.data", dir.absolutePath)
    val store = Store(dir)
    val v1 = "vless://11111111-2222-3333-4444-555555555555@203.0.113.5:443?security=reality&pbk=K&sni=www.speedtest.net&type=tcp#DE-1"
    store.edit {
        it.copy(
            ribbons = listOf(
                Ribbon("r1", "01", "https://panel.example.com/sub/AbCdEf123456", listOf(
                    Cfg("c1", "آلمان ۱", "VLESS", "203.0.113.5", 443, "k", v1),
                    Cfg("c2", "Iran-entry", "VLESS", "198.51.100.7", 443, "k", v1.replace("203.0.113.5", "198.51.100.7")),
                    Cfg("c3", "tuic test", "TUIC", "198.51.100.9", 443, "k", "tuic://u:p@198.51.100.9:443#t"),
                ), entries = listOf("198.51.100.7"), hours = 24),
                Ribbon("r2", "02"),
            ),
            tunnels = listOf(WgTun("w1", "01 · gaming", "[Interface]\nPrivateKey = x\nAddress = 10.0.0.2/32\n\n[Peer]\nPublicKey = y\nAllowedIPs = 0.0.0.0/0\nEndpoint = 203.0.113.5:51820\n", "r1")),
            selected = "c1",
        )
    }
    val vm = Vm(store, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined))
    vm.pings["c1"] = 84; vm.pings["c2"] = 640; vm.pings["c3"] = -1; vm.pings["w1"] = 120
    for ((i, name) in listOf(0 to "dns", 1 to "vpn", 2 to "wireguard", 3 to "settings")) {
        vm.tab = if (i == 3) 1 else i
        vm.settingsOpen = i == 3
        val scene = ImageComposeScene(470 * 2, 880 * 2, Density(2f)) {
            CompositionLocalProvider(LocalAppVisible provides mutableStateOf(false)) {
                XoTheme { Root(vm, null, onExit = {}) }
            }
        }
        var img = scene.render(0)
        for (t in 1..40) img = scene.render(t * 50_000_000L)
        File(out, "$name.png").writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
        scene.close()
    }
    println("preview written to $out")
    kotlin.system.exitProcess(0)
}
