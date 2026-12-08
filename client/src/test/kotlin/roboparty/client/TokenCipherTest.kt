package roboparty.client

import java.util.Base64
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/** JVM coverage of the AES-GCM token envelope used by [SecureTokenStore]. */
class TokenCipherTest {

    private fun newKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun `round trips an unicode token`() {
        val key = newKey()
        val token = "session-token-令牌-🔑"

        assertEquals(token, TokenCipher.decrypt(TokenCipher.encrypt(token, key), key))
    }

    @Test
    fun `uses a fresh iv for every payload`() {
        val key = newKey()
        val token = "same-token"

        val first = TokenCipher.encrypt(token, key)
        val second = TokenCipher.encrypt(token, key)

        assertNotEquals(first, second)
        assertEquals(token, TokenCipher.decrypt(first, key))
        assertEquals(token, TokenCipher.decrypt(second, key))
    }

    @Test
    fun `rejects a payload that is not base64`() {
        assertNull(TokenCipher.decrypt("!!!not-base64!!!", newKey()))
    }

    @Test
    fun `rejects a payload shorter than the iv`() {
        val encoded = Base64.getEncoder().encodeToString(ByteArray(4))

        assertNull(TokenCipher.decrypt(encoded, newKey()))
    }

    @Test
    fun `rejects a payload wrapped with another key`() {
        val encoded = TokenCipher.encrypt("token", newKey())

        assertNull(TokenCipher.decrypt(encoded, newKey()))
    }

    @Test
    fun `rejects a payload with a corrupted tag`() {
        val key = newKey()
        val bytes = Base64.getDecoder().decode(TokenCipher.encrypt("token", key))
        bytes[bytes.size - 1] = (bytes[bytes.size - 1] + 1).toByte()

        assertNull(TokenCipher.decrypt(Base64.getEncoder().encodeToString(bytes), key))
    }
}
