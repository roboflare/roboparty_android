package roboparty.client

import okhttp3.CertificatePinner
import okhttp3.OkHttpClient
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

object TlsPinTrust {
    fun normalise(pin: String): String = pin.trim()
        .lowercase()
        .removePrefix("sha256:")
        .replace(":", "")
        .replace(" ", "")

    fun buildClient(host: String, pinHex: String): OkHttpClient {
        val pin = normalise(pinHex)
        require(pin.length == 64 && pin.all { it in '0'..'9' || it in 'a'..'f' }) {
            "TLS SPKI pin must be 64 hex characters"
        }
        val pinBase64 = Base64.getEncoder().encodeToString(hexToBytes(pin))
        val trustManager = PinnedTrustManager(pin)
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trustManager), null)
        }
        return OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .pingInterval(10, TimeUnit.SECONDS)
            .certificatePinner(CertificatePinner.Builder().add(host, "sha256/$pinBase64").build())
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .build()
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

private class PinnedTrustManager(
    private val pin: String,
) : X509TrustManager {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("empty certificate chain")
        val observed = MessageDigest.getInstance("SHA-256")
            .digest(leaf.publicKey.encoded)
            .joinToString("") { "%02x".format(it) }
        if (!constantTimeEquals(observed, pin)) {
            throw CertificateException("TLS SPKI pin mismatch")
        }
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }
}
