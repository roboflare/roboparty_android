package roboparty.client

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class SecureTokenStore(
    context: Context,
    private val alias: String = "roboparty-session-token",
) : TokenStore {
    private val dataStore = context.applicationContext.robotDataStore

    override suspend fun save(token: String) {
        val encoded = TokenCipher.encrypt(token, secretKey())
        dataStore.edit { it[TOKEN] = encoded }
    }

    override suspend fun load(): String? {
        val encoded = dataStore.data.first()[TOKEN] ?: return null
        // A rotated or wiped Keystore key must read as "no token", not as a crash.
        return try {
            TokenCipher.decrypt(encoded, secretKey())
        } catch (_: Exception) {
            null
        }
    }

    override suspend fun clear() {
        dataStore.edit { it.remove(TOKEN) }
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val existing = keyStore.getKey(alias, null) as? SecretKey
        if (existing != null) return existing

        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        generator.init(spec)
        return generator.generateKey()
    }

    private companion object {
        val TOKEN = stringPreferencesKey("session_token")
    }
}

/**
 * AES-GCM envelope for the session token: `iv || ciphertext`, base64-encoded.
 *
 * Kept separate from [SecureTokenStore] so the payload format can be verified on the JVM
 * without an Android Keystore; the store only supplies the key and the DataStore slot.
 */
internal object TokenCipher {
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val IV_LENGTH = 12
    private const val TAG_LENGTH_BITS = 128

    fun encrypt(token: String, key: SecretKey): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val combined = cipher.iv + cipher.doFinal(token.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(combined)
    }

    /** Returns null when the payload cannot be decoded or authenticated. */
    fun decrypt(encoded: String, key: SecretKey): String? {
        return try {
            val combined = Base64.getDecoder().decode(encoded)
            if (combined.size <= IV_LENGTH) {
                null
            } else {
                val iv = combined.copyOfRange(0, IV_LENGTH)
                val ciphertext = combined.copyOfRange(IV_LENGTH, combined.size)
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_LENGTH_BITS, iv))
                String(cipher.doFinal(ciphertext), Charsets.UTF_8)
            }
        } catch (_: Exception) {
            null
        }
    }
}
