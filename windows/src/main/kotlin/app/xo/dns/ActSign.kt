package app.xo.dns

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 0.4.9 (issue #1, finding 2): signed activation, XRay One >= 0.28.5
 * (sniact.go). The key never crosses the network; the entry gets
 * /xo-act2/<id>/<unix seconds>/<sig>, good for five minutes and once.
 */
object ActSign {
    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    fun id(key: String): String =
        hex(MessageDigest.getInstance("SHA-256").digest("xo-act-id:$key".toByteArray())).take(16)

    fun sig(key: String, ts: Long): String {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(key.toByteArray(), "HmacSHA256"))
        return hex(m.doFinal("xo-act2|$ts".toByteArray())).take(32)
    }

    fun path(key: String, ts: Long): String = "/xo-act2/${id(key)}/$ts/${sig(key, ts)}"
}
