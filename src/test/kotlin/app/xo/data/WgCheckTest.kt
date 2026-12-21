package app.xo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WgCheckTest {
    private val full = """
        [Interface]
        PrivateKey = x
        Address = 10.0.0.2/32
        DNS = 1.1.1.1

        [Peer]
        PublicKey = y
        AllowedIPs = 0.0.0.0/0, ::/0
        Endpoint = 1.2.3.4:51820
    """.trimIndent()

    private val partial = """
        [Interface]
        PrivateKey = x
        Address = 10.0.0.2/32

        [Peer]
        PublicKey = y
        AllowedIPs = 0.0.0.0/0
        Endpoint = 1.2.3.4:51820
    """.trimIndent()

    @Test fun fullTunnelIsFine() {
        assertTrue(WgCheck.check(full).ok)
        assertNull(WgCheck.check(full).warning())
        assertEquals(full, WgCheck.fix(full))
    }

    @Test fun missingV6AndDnsIsCaught() {
        val r = WgCheck.check(partial)
        assertTrue(r.v4); assertFalse(r.v6); assertFalse(r.dns)
        assertTrue(r.warning()!!.contains("IPv6"))
    }

    @Test fun splitRoutesCount() {
        val c = partial.replace("AllowedIPs = 0.0.0.0/0", "AllowedIPs = 0.0.0.0/1, 128.0.0.0/1, ::/1, 8000::/1")
        val r = WgCheck.check(c)
        assertTrue(r.v4); assertTrue(r.v6)
    }

    @Test fun fixMakesItFull() {
        val f = WgCheck.fix(partial)
        assertTrue(WgCheck.check(f).ok)
        assertTrue(f.contains("AllowedIPs = 0.0.0.0/0, ::/0"))
        // DNS lands inside [Interface], before the blank line
        assertTrue(f.indexOf("DNS = 1.1.1.1") < f.indexOf("[Peer]"))
    }

    @Test fun fixAddsAllowedIpsWhenMissing() {
        val c = partial.lines().filterNot { it.startsWith("AllowedIPs") }.joinToString("\n")
        assertTrue(WgCheck.check(WgCheck.fix(c)).ok)
    }
}
