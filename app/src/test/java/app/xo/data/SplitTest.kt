package app.xo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitTest {
    private val conf = "[Interface]\nPrivateKey = k\nAddress = 10.0.0.2/32\nExcludedApplications = com.old\n\n[Peer]\nPublicKey = p\nAllowedIPs = 0.0.0.0/0\n"

    @Test fun offLeavesConf() {
        assertEquals(conf, Split.wgConf(conf, Split(), "app.xo.client"))
        assertEquals(conf, Split.wgConf(conf, Split(Split.Mode.ONLY, emptyList()), "app.xo.client"))
    }

    @Test fun onlyIncludesAppsAndSelf() {
        val r = Split.wgConf(conf, Split(Split.Mode.ONLY, listOf("org.telegram")), "app.xo.client")
        assertTrue(r.contains("IncludedApplications = org.telegram, app.xo.client\n\n[Peer]"))
        assertFalse(r.contains("com.old"))
    }

    @Test fun exceptExcludesApps() {
        val r = Split.wgConf("[Interface]\nPrivateKey = k\n[Peer]\nPublicKey = p", Split(Split.Mode.EXCEPT, listOf("a.b", "app.xo.client")), "app.xo.client")
        assertEquals("[Interface]\nPrivateKey = k\nExcludedApplications = a.b\n[Peer]\nPublicKey = p", r)
    }

    @Test fun jsonRoundTrip() {
        val s = Split(Split.Mode.EXCEPT, listOf("chrome.exe", "C:/Games/"))
        assertEquals(s, Split.fromJson(s.toJson()))
        assertEquals(Split(), Split.fromJson(null))
        assertEquals("C:/Program Files/x.exe", Split.winProcess("\"C:\\Program Files\\x.exe\""))
    }
}
