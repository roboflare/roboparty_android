package roboparty.client

import okhttp3.tls.HeldCertificate
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** JVM coverage of the SPKI pin enforcement that runs inside the TLS handshake. */
class TlsPinTrustTest {

    private val certificate: X509Certificate = HeldCertificate.Builder()
        .commonName("pinned-test")
        .build()
        .certificate

    private fun pinOf(cert: X509Certificate): String = MessageDigest.getInstance("SHA-256")
        .digest(cert.publicKey.encoded)
        .joinToString("") { "%02x".format(it) }

    @Test
    fun `accepts a certificate whose spki matches the pin`() {
        // Reaching the next line means the certificate was accepted.
        PinnedTrustManager(pinOf(certificate)).checkServerTrusted(arrayOf(certificate), "ECDHE_RSA")
    }

    @Test
    fun `rejects a certificate with a different pin`() {
        val manager = PinnedTrustManager("00".repeat(32))

        val error = assertFailsWith<CertificateException> {
            manager.checkServerTrusted(arrayOf(certificate), "ECDHE_RSA")
        }

        assertTrue(error.message.orEmpty().contains("pin mismatch"))
    }

    @Test
    fun `rejects an expired certificate even when the pin matches`() {
        val now = System.currentTimeMillis()
        val expired = HeldCertificate.Builder()
            .commonName("expired-test")
            .validityInterval(now - 48 * 60 * 60 * 1000, now - 24 * 60 * 60 * 1000)
            .build()
            .certificate

        val error = assertFailsWith<CertificateException> {
            PinnedTrustManager(pinOf(expired)).checkServerTrusted(arrayOf(expired), "ECDHE_RSA")
        }

        assertTrue(error.message.orEmpty().contains("not currently valid"))
    }

    @Test
    fun `rejects a certificate that is not yet valid even when the pin matches`() {
        val now = System.currentTimeMillis()
        val future = HeldCertificate.Builder()
            .commonName("future-test")
            .validityInterval(now + 24 * 60 * 60 * 1000, now + 48 * 60 * 60 * 1000)
            .build()
            .certificate

        val error = assertFailsWith<CertificateException> {
            PinnedTrustManager(pinOf(future)).checkServerTrusted(arrayOf(future), "ECDHE_RSA")
        }

        assertTrue(error.message.orEmpty().contains("not currently valid"))
    }

    @Test
    fun `rejects an empty chain`() {
        val manager = PinnedTrustManager(pinOf(certificate))

        assertFailsWith<CertificateException> { manager.checkServerTrusted(null, "ECDHE_RSA") }
        assertFailsWith<CertificateException> { manager.checkServerTrusted(emptyArray(), "ECDHE_RSA") }
    }

    @Test
    fun `trusts client certificates and advertises no issuers`() {
        val manager = PinnedTrustManager(pinOf(certificate))

        manager.checkClientTrusted(null, "ECDHE_RSA")
        assertEquals(0, manager.acceptedIssuers.size)
    }

    @Test
    fun `normalises pins and rejects malformed ones`() {
        assertEquals("ab".repeat(32), TlsPinTrust.normalise("sha256:${"AB".repeat(32)}"))
        assertEquals("", TlsPinTrust.normalise("  sha256:  "))

        assertFailsWith<IllegalArgumentException> { TlsPinTrust.buildClient("robot.local", "abc") }
    }
}
