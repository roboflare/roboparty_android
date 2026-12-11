package roboparty.client

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyFactory
import java.security.KeyStore
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

@RunWith(AndroidJUnit4::class)
class AndroidAppKeyProviderTest {

    private val alias = "roboparty-android-app-key-test"

    @Before
    @After
    fun deleteAlias() {
        KeyStore.getInstance("AndroidKeyStore").apply {
            load(null)
            if (containsAlias(alias)) deleteEntry(alias)
        }
    }

    @Test
    fun generatesP256KeyReusesAliasAndSignsVerifiably() {
        val provider = AndroidAppKeyProvider(alias)

        val der = Base64.getDecoder().decode(provider.publicKeyDerBase64)
        val publicKey = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(der))
        assertTrue(publicKey is ECPublicKey)
        assertEquals(256, (publicKey as ECPublicKey).params.order.bitLength())
        assertEquals(16, provider.appKeyId.length)
        assertTrue(provider.appKeyId.all { it in '0'..'9' || it in 'a'..'f' })

        val signature = Signature.getInstance("SHA256withECDSA")
        signature.initVerify(publicKey)
        signature.update("pairing-challenge".toByteArray(Charsets.UTF_8))
        assertTrue(signature.verify(Base64.getDecoder().decode(provider.sign("pairing-challenge"))))

        val reused = AndroidAppKeyProvider(alias)
        assertEquals(provider.publicKeyDerBase64, reused.publicKeyDerBase64)
        assertEquals(provider.appKeyId, reused.appKeyId)
    }
}
