package app.xo.xray

import app.xo.data.Split
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SplitRouteTest {
    private val proxy = JSONObject().put("protocol", "vless").put("settings", JSONObject())

    private fun rules(s: Split) = JSONObject(XrayConfig.full(proxy, XrayConfig.Options(iranDirect = true, socksPort = 10808, split = s)))
        .getJSONObject("routing").getJSONArray("rules").let { a -> (0 until a.length()).map { a.getJSONObject(it) } }

    @Test fun offAddsNoProcessRule() {
        assertTrue(rules(Split()).none { it.has("process") })
        assertTrue(rules(Split(Split.Mode.ONLY, emptyList())).none { it.has("process") })
    }

    @Test fun exceptGoesDirectBeforeTheRest() {
        val r = rules(Split(Split.Mode.EXCEPT, listOf("C:\\Games\\game.exe")))
        val i = r.indexOfFirst { it.has("process") }
        assertEquals("direct", r[i].getString("outboundTag"))
        assertEquals("C:/Games/game.exe", r[i].getJSONArray("process").getString(0))
        assertTrue(i < r.indexOfFirst { it.has("ip") })
    }

    @Test fun onlyProxiesListedAndSendsTheRestDirectLast() {
        val r = rules(Split(Split.Mode.ONLY, listOf("telegram.exe")))
        val p = r[r.size - 2]; val last = r.last()
        assertEquals("proxy", p.getString("outboundTag")); assertTrue(p.has("process") && p.has("ip"))
        assertEquals("direct", last.getString("outboundTag")); assertTrue(last.has("ip") && !last.has("process"))
    }
}
