package app.xo.win

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.ServerSocket
import java.util.Base64

class WgConfTest {
    private val k1 = Base64.getEncoder().encodeToString(ByteArray(32) { 1 })
    private val k2 = Base64.getEncoder().encodeToString(ByteArray(32) { 2 })
    private fun conf(extraPeer: String = "", iface: String = "") =
        "[Interface]\nPrivateKey = $k1\nAddress = 10.0.0.2/32, fd00::2/128\nDNS = 1.1.1.1\nMTU = 1420\n$iface\n[Peer]\nPublicKey = $k2\nAllowedIPs = 0.0.0.0/0, ::/0\nEndpoint = 203.0.113.5:51820\nPersistentKeepalive = 25\n$extraPeer"

    @Test fun goodConfs() {
        assertNull(WgConf.check(conf()))
        assertNull(WgConf.check(conf().replace("\n", "\r\n")))
        assertNull(WgConf.check(conf("PresharedKey = $k1\n")))
        // what Links.wgConf makes from a panel link
        val (_, c) = app.xo.data.Links.wgConf("wireguard://${java.net.URLEncoder.encode(k1, "UTF-8")}@[2001:db8::1]:2408?publickey=${java.net.URLEncoder.encode(k2, "UTF-8")}#w")!!
        assertNull(WgConf.check(c))
    }

    @Test fun badConfs() {
        assertNotNull(WgConf.check(conf().replace(k1, "short")))
        assertNotNull(WgConf.check(conf().replace(k2, "nope")))
        assertNotNull(WgConf.check(conf().replace("Address = 10.0.0.2/32, fd00::2/128\n", "")))
        assertNotNull(WgConf.check(conf().substringBefore("[Peer]")))
        assertNotNull(WgConf.check(conf().replace("AllowedIPs = 0.0.0.0/0, ::/0\n", "")))
        assertNotNull(WgConf.check(conf().replace("203.0.113.5:51820", "203.0.113.5")))
        assertNotNull(WgConf.check(conf(iface = "[Bogus]\n")))
        assertNotNull(WgConf.check("vless://x"))
    }

    @Test fun wgDump() {
        val d = "privkey\tpubkey\t51820\toff\n" +
            "peer1\t(none)\t203.0.113.5:51820\t0.0.0.0/0\t1733230000\t1048576\t2048\t25\n" +
            "peer2\t(none)\t(none)\t10.0.0.0/8\t0\t10\t20\toff\n"
        val s = WgWin.parseDump(d)!!
        assertEquals(1048586L, s.rx); assertEquals(2068L, s.tx); assertEquals(1733230000L * 1000, s.handshake)
        assertEquals(0L, WgWin.parseDump("privkey\tpubkey\t51820\toff\n")!!.rx)
        assertNull(WgWin.parseDump(""))
    }
}

class ElevationTest {
    @Test fun relaunchesTheLauncherWhenThereIsOne() {
        assertEquals(listOf("C:\\Program Files\\X1\\X1.exe", "--elevated"),
            Elevation.selfCommand("C:\\Program Files\\X1\\X1.exe", "C:\\Program Files\\X1\\X1.exe", listOf("-Xmx256m"), "a.jar", Elevation.MAIN, listOf("--elevated")))
    }

    @Test fun rebuildsTheJavaCommandOtherwise() {
        val c = Elevation.selfCommand(null, "C:\\X1\\runtime\\bin\\javaw.exe", listOf("-Dx1.bin=C:\\X1\\bin", "-agentlib:jdwp=x"), "C:\\X1\\app\\a.jar;C:\\X1\\app\\b.jar", Elevation.MAIN, listOf("--elevated"))
        assertEquals(listOf("C:\\X1\\runtime\\bin\\javaw.exe", "-Dx1.bin=C:\\X1\\bin", "-cp", "C:\\X1\\app\\a.jar;C:\\X1\\app\\b.jar", "app.xo.win.MainKt", "--elevated"), c)
    }

    @Test fun startProcessQuoting() {
        val s = Elevation.startElevatedScript(listOf("C:\\Program Files\\X1\\runtime\\bin\\javaw.exe", "-Dx1.bin=C:\\Program Files\\X1\\bin", "-cp", "C:\\it's\\a.jar", "--elevated"))
        assertEquals(
            "Start-Process -FilePath 'C:\\Program Files\\X1\\runtime\\bin\\javaw.exe' -ArgumentList '\"-Dx1.bin=C:\\Program Files\\X1\\bin\"','-cp','C:\\it''s\\a.jar','--elevated' -Verb RunAs", s
        )
        assertEquals("Start-Process -FilePath 'C:\\X1\\X1.exe' -Verb RunAs", Elevation.startElevatedScript(listOf("C:\\X1\\X1.exe")))
    }
}

class Socks5Test {
    /** A one-connection fake: answers the SOCKS5 handshake, then two HTTP 204s. */
    @Test fun handshakeAndResponses() {
        val srv = ServerSocket(0)
        var seenHost = ""
        val t = Thread {
            srv.accept().use { c ->
                val i = c.getInputStream(); val o = c.getOutputStream()
                i.readNBytes(3); o.write(byteArrayOf(5, 0)); o.flush()
                val h = i.readNBytes(5); val name = String(i.readNBytes(h[4].toInt())); i.readNBytes(2)
                seenHost = name
                o.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0)); o.flush()
                o.write("ok".toByteArray()); o.flush()
            }
        }.apply { start() }
        java.net.Socket("127.0.0.1", srv.localPort).use { s ->
            Socks5.connect(s, "www.gstatic.com", 443)
            assertEquals('o'.code, s.getInputStream().read())
        }
        t.join(3000); srv.close()
        assertEquals("www.gstatic.com", seenHost)
    }

    @Test fun readsHttpResponses() {
        val two = "HTTP/1.1 204 No Content\r\nContent-Length: 0\r\nDate: x\r\n\r\nHTTP/1.1 200 OK\r\nContent-Length: 3\r\n\r\nabcHTTP/1.1 404 Not Found\r\n\r\n"
        val i = ByteArrayInputStream(two.toByteArray())
        assertEquals(204, Socks5.readResponse(i))
        assertEquals(200, Socks5.readResponse(i))
        assertEquals(404, Socks5.readResponse(i))
    }
}

class PrefsTest {
    @Test fun survivesReload() {
        val f = java.nio.file.Files.createTempDirectory("x1p").toFile().resolve("settings.properties")
        val p = Prefs(f)
        assertEquals(true, p.getBoolean("iran_direct", true))
        p.putBoolean("iran_direct", false); p.putString("wg_up", "abc"); p.putString("x", "سلام")
        p.putString("wg_up", "def")
        val q = Prefs(f)
        assertEquals(false, q.getBoolean("iran_direct", true))
        assertEquals("def", q.getString("wg_up"))
        assertEquals("سلام", q.getString("x"))
        q.remove("wg_up")
        assertEquals("", Prefs(f).getString("wg_up"))
        assertTrue(f.exists())
    }
}

class XrayWinTest {
    @Test fun ctrlCScriptTargetsThePid() {
        val s = XrayWin.ctrlC(4242)
        assertTrue(s.contains("AttachConsole(4242)"))
        assertTrue(s.contains("GenerateConsoleCtrlEvent(0, 0)"))
        assertTrue(s.contains("\$true"))
        // a here-string closes only at the start of a line
        assertTrue(s.lines().any { it == "'@" })
    }
}
