package app.xo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class StoreTest {
    private val body = "dmxlc3M6Ly8xMTExMTExMS0yMjIyLTMzMzMtNDQ0NC01NTU1NTU1NTU1NTVAMjAzLjAuMTEzLjU6NDQzP2VuY3J5cHRpb249bm9uZSZzZWN1cml0eT1ub25lJnR5cGU9dGNwI3UxLXY="

    @Test fun ribbonsTunnelsAndSelectionSurviveRestart() {
        val dir = Files.createTempDirectory("x1s").toFile()
        val s = Store(dir)
        val r1 = s.addRibbon("", "")
        val r2 = s.addRibbon("", "")
        assertEquals(listOf("01", "02"), s.state.value.ribbons.map { it.name }) // auto names 01, 02
        val (n, w) = s.addManual(r1.id, Links.b64(body)!! + "\nwireguard://a%3D@203.0.113.5:51820?publickey=b%3D#gw")
        assertEquals(1, n); assertEquals(1, w)
        val cfg = s.state.value.ribbons.first().configs.first()
        s.select(cfg.id); s.selectVpn(cfg.id)
        // saved twice on purpose: on Windows the second save must replace the file
        s.renameRibbon(r2.id, "")
        val t = Store(dir).state.value
        assertEquals(2, t.ribbons.size)
        assertEquals(cfg.id, t.selected); assertEquals(cfg.id, t.vpnSelected)
        assertEquals(Links.credKey("11111111-2222-3333-4444-555555555555"), t.ribbons.first().configs.first().key)
        assertEquals("01 · gw", t.tunnels.single().name)
        assertTrue(dir.resolve("xo.json").exists())
        s.deleteRibbon(r1.id)
        assertEquals("", Store(dir).state.value.selected)
    }

    @Test fun overridesAndLearnedSitesSurviveRestart() {
        val dir = Files.createTempDirectory("x1l").toFile()
        val s = Store(dir)
        assertTrue(s.state.value.learnIr) // on by default, like Android
        s.setOverrides("  panel.example.ir\n", "bank.example.com")
        s.editLearned { it + app.xo.xray.LearnedSite("www.digikala.com", 10, 20) }
        s.setLearnIr(false)
        val t = Store(dir).state.value
        assertEquals("panel.example.ir", t.alwaysVpn); assertEquals("bank.example.com", t.alwaysDirect)
        assertEquals(listOf(app.xo.xray.LearnedSite("www.digikala.com", 10, 20)), t.learnedIr)
        assertEquals(false, t.learnIr)
        s.clearLearned()
        assertTrue(Store(dir).state.value.learnedIr.isEmpty())
        // same keys as the Android app's xo.json
        val j = dir.resolve("xo.json").readText()
        for (k in listOf("\"alwaysVpn\"", "\"alwaysDirect\"", "\"learnIr\"", "\"learnedIr\"")) assertTrue(k, j.contains(k))
    }
}
