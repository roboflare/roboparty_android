package roboparty.client

import java.security.KeyPair
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64

/** JVM-only P-256 key provider; deliberately kept out of the published AAR. */
class FakeAppKeyProvider(
    private val keyPair: KeyPair,
) : AppKeyProvider {
    override val appKeyId: String = sha256Hex(keyPair.public.encoded).take(16)

    override val publicKeyDerBase64: String =
        Base64.getEncoder().encodeToString(keyPair.public.encoded)

    override fun sign(message: String): String {
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keyPair.private)
        signer.update(message.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(signer.sign())
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
