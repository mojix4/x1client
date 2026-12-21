package app.xo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WgSelfTest {
    private val conf = "[Interface]\nPrivateKey = x\nAddress = 10.0.0.2/32\n\n[Peer]\nPublicKey = y\nAllowedIPs = 0.0.0.0/0\n"

    @Test fun addsLineInsideInterface() {
        val out = WgSelf.exclude(conf, "app.xo.client")
        assertTrue(out.indexOf("ExcludedApplications = app.xo.client") < out.indexOf("[Peer]"))
        assertTrue(out.indexOf("ExcludedApplications") > out.indexOf("Address"))
    }

    @Test fun appendsToExisting() {
        val c = conf.replace("Address = 10.0.0.2/32", "Address = 10.0.0.2/32\nExcludedApplications = com.a")
        assertTrue(WgSelf.exclude(c, "app.xo.client").contains("ExcludedApplications = com.a, app.xo.client"))
        assertEquals(WgSelf.exclude(c, "com.a"), c)
    }

    @Test fun includedListLeftAlone() {
        val c = conf.replace("Address = 10.0.0.2/32", "Address = 10.0.0.2/32\nIncludedApplications = com.b")
        assertEquals(c, WgSelf.exclude(c, "app.xo.client"))
    }
}
