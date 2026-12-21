package app.xo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateTest {
    private val json = """[
      {"tag_name":"win-v0.3.0","draft":false,"prerelease":false,"html_url":"w","body":"","assets":[{"name":"X1-windows-0.3.0.msi","browser_download_url":"https://x/w.msi","size":5}]},
      {"tag_name":"v0.5.1","draft":true,"prerelease":false,"assets":[{"name":"X1-v0.5.1.apk","browser_download_url":"https://x/d.apk"}]},
      {"tag_name":"v0.5.0","draft":false,"prerelease":false,"html_url":"p","body":"n","assets":[{"name":"X1-v0.5.0.apk","browser_download_url":"https://x/a.apk","size":9}]},
      {"tag_name":"v0.4.10","draft":false,"prerelease":false,"assets":[{"name":"X1-v0.4.10.apk","browser_download_url":"https://x/b.apk"}]},
      {"tag_name":"v0.6.0","draft":false,"prerelease":true,"assets":[{"name":"X1-v0.6.0.apk","browser_download_url":"https://x/c.apk"}]}
    ]"""

    @Test fun compare() {
        assertTrue(Update.newer("0.4.10", "0.4.9"))
        assertTrue(Update.newer("win-v0.2.1", "0.2.0"))
        assertFalse(Update.newer("0.5.0", "0.5.0"))
        assertFalse(Update.newer("0.4.9", "0.5"))
    }

    @Test fun pickAndroid() {
        val r = Update.pick(json, Regex("^v\\d"), ".apk")!!
        assertEquals("0.5.0", r.version); assertEquals("https://x/a.apk", r.url)
    }

    @Test fun pickWindows() {
        assertEquals("0.3.0", Update.pick(json, Regex("^win-v\\d"), ".msi")!!.version)
        assertNull(Update.pick(json, Regex("^win-v\\d"), ".exe"))
    }

    @Test fun viaVpnFallsBackStraight() {
        val socks = java.net.Proxy(java.net.Proxy.Type.SOCKS, java.net.InetSocketAddress("127.0.0.1", 1))
        val seen = mutableListOf<java.net.Proxy?>()
        val r = Update.viaVpn(socks) { p -> seen += p; if (p != null) throw java.io.IOException("vpn down") else "ok" }
        assertEquals("ok", r); assertEquals(listOf(socks, null), seen)
        assertEquals("x", Update.viaVpn(null) { p -> assertNull(p); "x" })
    }
}
