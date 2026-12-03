package app.xo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Links exactly as XRay One writes them. */
class LinksTest {
    private val wg = "wireguard://uFv7m4m4l0b0dGJvM0x4W0b1aE6wq8yS5cH2gB7m%2B%2Fo%3D@203.0.113.5:51820?address=10.0.0.2%2F32&mtu=1420&publickey=fbl%2F8NN%2FvVYtL88yqGV%2Bbq%2FwugL1EcNfPmTJWdGtzm8%3D#%D8%B9%D9%84%DB%8C%20test-wg-in"
    private val body = "d2lyZWd1YXJkOi8vdUZ2N200bTRsMGIwZEdKdk0weDRXMGIxYUU2d3E4eVM1Y0gyZ0I3bSUyQiUyRm8lM0RAMjAzLjAuMTEzLjU6NTE4MjA/YWRkcmVzcz0xMC4wLjAuMiUyRjMyJm10dT0xNDIwJnB1YmxpY2tleT1mYmwlMkY4Tk4lMkZ2Vll0TDg4eXFHViUyQmJxJTJGd3VnTDFFY05mUG1USldkR3R6bTglM0QjJUQ4JUI5JUQ5JTg0JURCJThDJTIwdGVzdC13Zy1pbgp2bGVzczovLzExMTExMTExLTIyMjItMzMzMy00NDQ0LTU1NTU1NTU1NTU1NUAyMDMuMC4xMTMuNTo0NDM/ZW5jcnlwdGlvbj1ub25lJnNlY3VyaXR5PW5vbmUmdHlwZT10Y3AjdTEtdg=="

    @Test fun subscriptionBody() {
        val links = Links.splitBody(body)
        assertEquals(2, links.size)
        assertTrue(Links.isWg(links[0]))
        val v = Links.parse(links[1])!!
        assertEquals("VLESS", v.kind); assertEquals("203.0.113.5", v.host); assertEquals(443, v.port)
        assertEquals("11111111-2222-3333-4444-555555555555", v.cred); assertEquals("u1-v", v.name)
    }

    @Test fun wireguardConf() {
        val (name, conf) = Links.wgConf(wg)!!
        assertEquals("علی test-wg-in", name)
        assertTrue(conf.contains("PrivateKey = uFv7m4m4l0b0dGJvM0x4W0b1aE6wq8yS5cH2gB7m+/o="))
        assertTrue(conf.contains("PublicKey = fbl/8NN/vVYtL88yqGV+bq/wugL1EcNfPmTJWdGtzm8="))
        assertTrue(conf.contains("Address = 10.0.0.2/32"))
        assertTrue(conf.contains("Endpoint = 203.0.113.5:51820"))
        assertEquals("203.0.113.5:51820", Links.wgEndpoint(conf))
    }

    @Test fun wireguardOtherSpellings() {
        val (_, conf) = Links.wgConf("wg://[2001:db8::1]:2408?privatekey=aaa%3D&public_key=bbb%3D&ip=172.16.0.2/32#w")!!
        assertTrue(conf.contains("PrivateKey = aaa=")); assertTrue(conf.contains("PublicKey = bbb="))
        assertTrue(conf.contains("Endpoint = [2001:db8::1]:2408"))
    }

    @Test fun rawConfBody() {
        val c = "[Interface]\nPrivateKey = x\nAddress = 10.0.0.2/32\n\n[Peer]\nPublicKey = y\nEndpoint = 1.2.3.4:51820\n"
        assertNotNull(Links.confInBody(c))
    }

    @Test fun keysMatchPanel() {
        assertEquals("a731c9d2d54d96960adf", Links.subKey("https://panel.example.com:2096/sub/AbCdEf123456"))
        assertEquals("107a57fea95d241ba1cd", Links.credKey("11111111-2222-3333-4444-555555555555"))
    }

    @Test fun otherSchemes() {
        val t = Links.parse("trojan://p%40ss@example.com:8443?security=tls#T%201")!!
        assertEquals("p@ss", t.cred); assertEquals("T 1", t.name); assertEquals(8443, t.port)
        val h = Links.parse("hy2://pw@[2001:db8::2]:443/?sni=x#h")!!
        assertEquals("2001:db8::2", h.host)
        val s = Links.parse("ss://Y2hhY2hhMjAtaWV0Zi1wb2x5MTMwNTpwYXNz@1.2.3.4:8388#s")!!
        assertEquals("pass", s.cred); assertEquals(8388, s.port)
    }
}

class PingerTest {
    @Test fun clientHelloIsWellFormed() {
        val h = Pinger.clientHello("www.example.com")
        assertEquals(0x16, h[0].toInt())
        val recLen = ((h[3].toInt() and 0xff) shl 8) or (h[4].toInt() and 0xff)
        assertEquals(h.size - 5, recLen)
        val hsLen = ((h[6].toInt() and 0xff) shl 16) or ((h[7].toInt() and 0xff) shl 8) or (h[8].toInt() and 0xff)
        assertEquals(recLen - 4, hsLen)
    }

    @Test fun targets() {
        val c = Cfg("a", "n", "VLESS", "1.2.3.4", 443, "k", "vless://u@1.2.3.4:443?security=reality&sni=www.microsoft.com#n")
        val t = Pinger.target(c)
        assertEquals(Pinger.Mode.TLS, t.mode); assertEquals("www.microsoft.com", t.sni)
        assertEquals(Pinger.Mode.UDP, Pinger.target(c.copy(raw = "hy2://p@1.2.3.4:443#h")).mode)
        assertEquals(Pinger.Mode.PLAIN, Pinger.target(c.copy(raw = "vless://u@1.2.3.4:80?security=none&type=ws#n")).mode)
    }
}
