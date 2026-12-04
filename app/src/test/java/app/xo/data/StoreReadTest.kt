package app.xo.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.File

class StoreReadTest {
    @Test fun readsSettingsAndLearnedSitesWithoutWriting() {
        val f = File.createTempFile("xo-store", ".json")
        f.writeText("""{"ribbons":[],"alwaysVpn":"panel.example.ir","alwaysDirect":"example.com","learnIr":false,
            "learnedIr":[{"h":"digikala.com","t":10,"u":20}]}""")
        val before = f.lastModified()
        val st = Store.read(f)
        assertEquals("panel.example.ir", st.alwaysVpn)
        assertEquals("example.com", st.alwaysDirect)
        assertFalse(st.learnIr)
        assertEquals(listOf(app.xo.xray.LearnedSite("digikala.com", 10, 20)), st.learnedIr)
        assertEquals(before, f.lastModified())
        f.delete()
    }

    @Test fun missingOrBrokenFileIsEmptyState() {
        assertEquals(State(), Store.read(File("/nonexistent/xo.json")))
        val f = File.createTempFile("xo-store", ".json"); f.writeText("{half")
        assertEquals(State(), Store.read(f))
        f.delete()
    }
}
