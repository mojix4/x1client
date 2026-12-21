package app.xo.win

import java.io.File

/** Where X1 keeps things on Windows (and, for development only, elsewhere). */
object Paths {
    val isWindows: Boolean = System.getProperty("os.name").orEmpty().startsWith("Windows")

    /** The user's data: ribbons, settings, crash report. %APPDATA%\X1 */
    val data: File by lazy {
        (System.getProperty("x1.data")?.let { File(it) }
            ?: System.getenv("APPDATA")?.takeIf { isWindows }?.let { File(it, "X1") }
            ?: File(System.getProperty("user.home"), ".x1")).also { it.mkdirs() }
    }

    /**
     * Machine state that must survive a crash and be put back by any X1 run:
     * the DNS backup, the WireGuard conf, the Xray PID. %ProgramData%\X1
     * (only administrators can change files there once written).
     */
    val state: File by lazy {
        (System.getProperty("x1.state")?.let { File(it) }
            ?: System.getenv("ProgramData")?.takeIf { isWindows }?.let { File(it, "X1") }
            ?: File(data, "state")).also { it.mkdirs() }
    }

    /**
     * xray.exe, wintun.dll, geoip.dat, geosite.dat, wireguard.exe, wg.exe.
     * The MSI/app-image puts them in the app's resources dir (Compose sets
     * compose.application.resources.dir); the portable zip passes -Dx1.bin.
     */
    val bin: File by lazy {
        listOfNotNull(System.getProperty("compose.application.resources.dir"), System.getProperty("x1.bin"), "resources/windows")
            .map { File(it) }.firstOrNull { File(it, "xray.exe").exists() }
            ?: File(System.getProperty("compose.application.resources.dir") ?: System.getProperty("x1.bin") ?: "resources/windows")
    }

    fun binFile(name: String) = File(bin, name)
}
