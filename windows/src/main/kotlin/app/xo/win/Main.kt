package app.xo.win

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Tray
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberTrayState
import androidx.compose.ui.window.rememberWindowState
import app.xo.data.Store
import app.xo.ui.LocalAppVisible
import app.xo.ui.Root
import app.xo.ui.Vm
import app.xo.ui.X1Icon
import app.xo.ui.XoTheme
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import kotlin.system.exitProcess
import kotlinx.coroutines.launch

/**
 * X1 for Windows.
 *   X1.exe                 the app (asks for admin through UAC when it is not elevated)
 *   X1.exe --restore-dns   no window: puts back a DNS change left by a crash (the boot task runs this)
 *   X1.exe --unblock       no window: removes kill switch filters left by a crash (0.1.2; a Windows restart does too)
 */
fun main(args: Array<String>) {
    if ("--unblock" in args) {
        // headless: removes kill switch filters a crashed X1 left (a Windows restart removes them too)
        val ok = try { KillSwitch.release(force = true); !KillSwitch.active } catch (_: Throwable) { false }
        exitProcess(if (ok) 0 else 1)
    }
    if (BootTask.ARG in args) {
        // headless: never touches Compose/Skia, so it also runs as SYSTEM before anyone logs in
        val ok = try { DnsMode.recover() } catch (_: Throwable) { false }
        exitProcess(if (ok) 0 else 1)
    }
    Crash.install()

    if (Paths.isWindows && !Elevation.isAdmin && "--elevated" !in args && "--no-elevate" !in args) {
        // a second copy, elevated through UAC, takes over; if the user says no, this one goes on without admin
        if (Elevation.relaunchElevated(args.toList() + "--elevated")) exitProcess(0)
    }

    // one X1 at a time (two would fight over DNS and Xray); a fresh elevated copy waits for the old one to close
    val lock = lockOrNull(waitMs = if ("--elevated" in args) 15_000 else 0) ?: exitProcess(0)

    if (!Paths.isWindows || Elevation.isAdmin) {
        // a crash or power cut left DNS changed or an Xray running: put things back first
        try { DnsMode.recover() } catch (e: Throwable) { Crash.write("recover dns", e) }
        try { XrayWin.cleanupStale() } catch (e: Throwable) { Crash.write("cleanup xray", e) }
        // 0.1.2: kill switch filters a crash left keep the internet closed: the VPN tab shows it (in the background,
        // the helper takes a few seconds to start)
        Thread({ try { XrayWin.recoverLeftover() } catch (e: Throwable) { Crash.write("kill switch leftover", e) } }, "x1-leftover")
            .apply { isDaemon = true; start() }
    }
    Runtime.getRuntime().addShutdownHook(Thread({
        // closing, logging off, Ctrl+C: DNS goes back and Xray stops (WireGuard is a service and stays, as on Android)
        try { DnsMode.stop() } catch (_: Throwable) {}
        try { XrayWin.stop() } catch (_: Throwable) {}
    }, "x1-exit"))

    val store = Store(Paths.data)
    // 0.2.1: X1's own pings go straight out of the real adapter while a tunnel is up
    if (Paths.isWindows) app.xo.data.Pinger.direct = { block -> XrayWin.direct(block = block) }
    // 0.5.1: a sub that fails through the tunnel (a server that only answers Iran) is tried straight out of the real adapter
    if (Paths.isWindows) store.other = { fetch ->
        if (!XrayWin.tunnelUp()) null else XrayWin.direct(proxy = true) { p, _ -> if (p == null) null else fetch(p) }
    }
    val crash = Crash.take()

    application(exitProcessOnExit = true) {
        val scope = rememberCoroutineScope()
        val vm = remember { Vm(store, scope) }
        var visible by remember { mutableStateOf(true) }
        val winState = rememberWindowState(size = DpSize(470.dp, 880.dp), position = WindowPosition.Aligned(androidx.compose.ui.Alignment.Center))
        val shown = remember { derivedStateOf { visible && !winState.isMinimized } }
        val tray = rememberTrayState()
        var trayHint by remember { mutableStateOf(false) }
        val icon = rememberVectorPainter(X1Icon.Tile)
        LaunchedEffect(Unit) { try { WgWin.sync() } catch (_: Throwable) {} }
        // 0.2.0: the auto-ping timer runs as long as X1 runs (window or tray)
        LaunchedEffect(Unit) { vm.startAutoPing() }
        // 0.2.4 (Android 0.5.3): pings kept across restarts; usage of each sub kept fresh
        LaunchedEffect(Unit) {
            vm.keepPings(Prefs.app.getString("pings", "{}")) { Prefs.app.putString("pings", it) }
            vm.startUsage()
        }
        // 0.2.0 (Android 0.4.9, issue #1 finding 1): a VPN that drops on its own gets a loud notification
        LaunchedEffect(Unit) {
            var wasUp = false
            XrayWin.status.collect { s ->
                val (up, alert) = DropWatch.next(wasUp, s)
                wasUp = up
                if (alert) tray.sendNotification(androidx.compose.ui.window.Notification("VPN قطع شد", DropWatch.text(s), androidx.compose.ui.window.Notification.Type.Warning))
            }
        }

        fun exitAll() {
            visible = false
            scope.launch {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { vm.allOffBlocking() }
                try { lock.release() } catch (_: Exception) {}
                exitApplication()
            }
        }

        // 0.2.1: the update button closes X1 the way the tray's exit does; a quiet check at most once a day
        LaunchedEffect(Unit) {
            vm.updateExit = { exitAll() }
            val last = Prefs.app.getLong("update_check", 0)
            if (System.currentTimeMillis() - last > 24 * 3600_000L) {
                Prefs.app.putLong("update_check", System.currentTimeMillis())
                vm.checkUpdate(silent = true)
            }
        }

        Tray(icon = icon, state = tray, tooltip = "X1", onAction = { visible = true; winState.isMinimized = false }) {
            Item("نمایش X1", onClick = { visible = true; winState.isMinimized = false })
            Separator()
            Item("خاموش کردن همه و خروج", onClick = { exitAll() })
        }
        Window(
            onCloseRequest = {
                // something is on: keep running in the tray (the connection needs X1); otherwise just close
                if (vm.anyOn) {
                    visible = false
                    if (!trayHint) { trayHint = true; tray.sendNotification(androidx.compose.ui.window.Notification("X1", "X1 در سینی کنار ساعت روشن است. برای خروج: راست‌کلیک ← خروج")) }
                } else exitAll()
            },
            state = winState, visible = visible, title = "X1", icon = icon,
        ) {
            window.minimumSize = java.awt.Dimension(400, 600)
            androidx.compose.runtime.CompositionLocalProvider(LocalAppVisible provides shown) {
                XoTheme { Root(vm, crash, onExit = { exitAll() }) }
            }
        }
    }
}

private fun lockOrNull(waitMs: Long): FileLock? {
    val until = System.currentTimeMillis() + waitMs
    while (true) {
        try {
            val ch = RandomAccessFile(File(Paths.data, "x1.lock"), "rw").channel
            val l = ch.tryLock()
            if (l != null) return l
            ch.close()
        } catch (_: Exception) {}
        if (System.currentTimeMillis() >= until) return null
        Thread.sleep(300)
    }
}
