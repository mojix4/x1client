package app.xo.dns

import org.junit.Assert.assertEquals
import org.junit.Test

class ActSignTest {
    // the same vector is in XRay One's sniact_test.go: both sides must agree
    @Test fun matchesServer() {
        val key = "0123456789abcdef0123"
        assertEquals("8cecd4b90fb9a7cc", ActSign.id(key))
        assertEquals("956acb2feb302b9ca2f0e93aa0f26d09", ActSign.sig(key, 1765000000))
        assertEquals("/xo-act2/8cecd4b90fb9a7cc/1765000000/956acb2feb302b9ca2f0e93aa0f26d09", ActSign.path(key, 1765000000))
    }
}
