package app.xo.xray

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class DirectTest {
    private val proxy = JSONObject("""{"protocol":"vless","settings":{},"streamSettings":{"network":"tcp","sockopt":{"tcpFastOpen":true}}}""")

    @Test fun delayBoundToAdapterWhileTunnelUp() {
        val j = JSONObject(XrayConfig.forDelay(proxy, 1080, "Wi-Fi"))
        val outs = j.getJSONArray("outbounds")
        val so = outs.getJSONObject(0).getJSONObject("streamSettings").getJSONObject("sockopt")
        assertEquals("Wi-Fi", so.getString("interface"))
        assertEquals(true, so.getBoolean("tcpFastOpen"))
        assertEquals("Wi-Fi", outs.getJSONObject(1).getJSONObject("streamSettings").getJSONObject("sockopt").getString("interface"))
    }

    @Test fun noTunnelNoBinding() {
        val j = JSONObject(XrayConfig.forDelay(proxy, 1080))
        assertFalse(j.getJSONArray("outbounds").getJSONObject(0).getJSONObject("streamSettings").getJSONObject("sockopt").has("interface"))
    }

    @Test fun directHelperOnlyGoesOut() {
        val j = JSONObject(XrayConfig.forDirect(1081, "Ethernet"))
        val outs = j.getJSONArray("outbounds")
        assertEquals(1, outs.length())
        assertEquals("freedom", outs.getJSONObject(0).getString("protocol"))
        assertEquals("127.0.0.1", j.getJSONArray("inbounds").getJSONObject(0).getString("listen"))
    }
}
