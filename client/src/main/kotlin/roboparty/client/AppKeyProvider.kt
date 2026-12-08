package roboparty.client

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.Signature
import java.util.Base64

interface AppKeyProvider {
    val appKeyId: String
    val publicKeyDerBase64: String

    fun sign(message: String): String
}

class AndroidAppKeyProvider(
    alias: String = "roboparty-app-key",
) : AppKeyProvider {

    private val keyPair: java.security.KeyPair = loadOrCreate(alias)
    private val der: ByteArray = keyPair.public.encoded

    override val appKeyId: String by lazy {
        sha256Hex(der).take(16)
    }

    override val publicKeyDerBase64: String by lazy {
        Base64.getEncoder().encodeToString(der)
    }

    override fun sign(message: String): String {
        val signer = Signature.getInstance("SHA256withECDSA")
        signer.initSign(keyPair.private)
        signer.update(message.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(signer.sign())
    }

    private fun loadOrCreate(alias: String): java.security.KeyPair {
        val keyStore = java.security.KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (keyStore.containsAlias(alias)) {
            val entry = keyStore.getEntry(alias, null) as? java.security.KeyStore.PrivateKeyEntry
                ?: throw IllegalStateException("unexpected keystore entry for $alias")
            return java.security.KeyPair(entry.certificate.publicKey, entry.privateKey)
        }

        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_SIGN,
        )
            .setKeySize(256)
            .setDigests(KeyProperties.DIGEST_SHA256)
            .build()
        val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
        generator.initialize(spec)
        return generator.generateKeyPair()
    }

    private fun sha256Hex(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

class FakeAppKeyProvider(
    private val keyPair: java.security.KeyPair,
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
        java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
